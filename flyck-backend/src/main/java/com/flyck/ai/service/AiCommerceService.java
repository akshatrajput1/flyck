package com.flyck.ai.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Service;

import com.flyck.ai.dto.AiCommerceDtos.DishCartPlan;
import com.flyck.ai.dto.AiCommerceDtos.DishIngredient;
import com.flyck.ai.dto.AiCommerceDtos.DishIngredientMatch;
import com.flyck.ai.dto.AiCommerceDtos.DishToCartResponse;
import com.flyck.ai.dto.AiCommerceDtos.GoalPlan;
import com.flyck.ai.dto.AiCommerceDtos.GoalToCartResponse;
import com.flyck.ai.dto.AiCommerceDtos.KnapsackPackItem;
import com.flyck.ai.dto.AiCommerceDtos.ProductMatchDto;
import com.flyck.common.metrics.FlyckMetrics;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AiCommerceService {

    private final SsrfSafeScraperService scraperService;
    private final LlmStructuredClient llmClient;
    private final PgVectorSearchService vectorSearch;

    public DishToCartResponse planDishToCart(
            Long storeId,
            String prompt,
            String recipeUrl,
            String dietaryPreference,
            String excludeAllergen) {
        long startNanos = FlyckMetrics.startTimerNanos();
        try {
            return planDishToCartInternal(storeId, prompt, recipeUrl, dietaryPreference, excludeAllergen);
        } finally {
            FlyckMetrics.recordDishToCartLatencyNanos(startNanos);
        }
    }

    private DishToCartResponse planDishToCartInternal(
            Long storeId,
            String prompt,
            String recipeUrl,
            String dietaryPreference,
            String excludeAllergen) {
        String sourceText = prompt != null ? prompt : "";
        if (recipeUrl != null && !recipeUrl.isBlank()) {
            sourceText = scraperService.scrapeRecipeText(recipeUrl);
        }
        if (sourceText.isBlank()) {
            throw new IllegalArgumentException("Provide a dish prompt or recipe URL");
        }

        DishCartPlan plan = llmClient.extractDishPlan(sourceText);
        List<DishIngredientMatch> coreMatches = mapIngredients(storeId, plan.coreIngredients(), true, dietaryPreference, excludeAllergen);
        List<DishIngredientMatch> pantryMatches = mapIngredients(storeId, plan.pantryStaples(), false, dietaryPreference, excludeAllergen);

        return new DishToCartResponse(plan, coreMatches, pantryMatches);
    }

    public GoalToCartResponse optimizeGoalToCart(Long storeId, String goalPrompt) {
        return optimizeGoalToCart(storeId, goalPrompt, null);
    }

    public GoalToCartResponse optimizeGoalToCart(Long storeId, String goalPrompt, BigDecimal explicitBudgetLimit) {
        if (explicitBudgetLimit != null && explicitBudgetLimit.signum() <= 0) {
            throw new IllegalArgumentException("budgetLimit must be greater than 0");
        }
        GoalPlan rawPlan = llmClient.extractGoalPlan(goalPrompt);
        GoalPlan plan = explicitBudgetLimit != null
                ? new GoalPlan(
                        rawPlan.days(),
                        rawPlan.dietaryPreference(),
                        rawPlan.dailyProteinTargetGrams(),
                        explicitBudgetLimit,
                        rawPlan.excludedAllergens(),
                        rawPlan.rawGoal())
                : rawPlan;
        if (plan.maxBudgetInr() != null && plan.maxBudgetInr().signum() <= 0) {
            throw new IllegalArgumentException("Budget must be greater than 0");
        }
        String excludeAllergen = plan.excludedAllergens() != null && !plan.excludedAllergens().isEmpty()
                ? plan.excludedAllergens().get(0)
                : null;

        List<ProductMatchDto> candidates = vectorSearch.searchStoreProducts(
                storeId,
                "high protein healthy nutrition meal prep " + plan.rawGoal(),
                plan.dietaryPreference(),
                excludeAllergen,
                30
        );

        return runGreedyKnapsack(plan, candidates);
    }

    /**
     * Java Greedy Knapsack pack-size optimizer: maximizes protein per rupee without exceeding maxBudgetInr.
     */
    public GoalToCartResponse runGreedyKnapsack(GoalPlan plan, List<ProductMatchDto> candidates) {
        BigDecimal maxBudget = plan.maxBudgetInr() != null && plan.maxBudgetInr().signum() > 0
                ? plan.maxBudgetInr()
                : new BigDecimal("650.00");
        double targetTotalProtein = (double) Math.max(1, plan.days()) * Math.max(1, plan.dailyProteinTargetGrams());

        List<ProductMatchDto> ranked = candidates.stream()
                .filter(c -> c.availableStock() > 0 && c.sellingPrice().signum() > 0 && c.proteinGrams() > 0)
                .sorted(Comparator
                        .comparingDouble((ProductMatchDto c) -> c.proteinGrams() / c.sellingPrice().doubleValue())
                        .reversed()
                        .thenComparing(Comparator.comparingDouble(ProductMatchDto::finalScore).reversed()))
                .toList();

        List<KnapsackPackItem> selected = new ArrayList<>();
        BigDecimal spent = BigDecimal.ZERO;
        double proteinAccumulated = 0.0;

        // First pass: diversify across top protein-per-rupee items (up to 3 packs per SKU, respecting stock & budget)
        for (ProductMatchDto item : ranked) {
            if (proteinAccumulated >= targetTotalProtein) {
                break;
            }
            BigDecimal remaining = maxBudget.subtract(spent);
            if (remaining.compareTo(item.sellingPrice()) < 0) {
                continue;
            }
            int maxAffordable = remaining.divideToIntegralValue(item.sellingPrice()).intValue();
            int packsNeededForTarget = (int) Math.ceil((targetTotalProtein - proteinAccumulated) / item.proteinGrams());
            int packs = Math.min(Math.min(3, item.availableStock()), Math.min(maxAffordable, Math.max(1, packsNeededForTarget)));
            if (packs <= 0) {
                continue;
            }
            BigDecimal lineCost = item.sellingPrice().multiply(BigDecimal.valueOf(packs)).setScale(2, RoundingMode.HALF_UP);
            double lineProtein = item.proteinGrams() * packs;
            spent = spent.add(lineCost);
            proteinAccumulated += lineProtein;

            selected.add(new KnapsackPackItem(
                    item.sku(),
                    item.name(),
                    item.unit(),
                    packs,
                    item.sellingPrice(),
                    lineCost,
                    Math.round(lineProtein * 10.0) / 10.0,
                    item.imageUrl(),
                    item.sponsored(),
                    item.sponsorTag()
            ));
        }

        BigDecimal remainingBudget = maxBudget.subtract(spent).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        double dailyProtein = Math.round((proteinAccumulated / Math.max(1, plan.days())) * 10.0) / 10.0;

        return new GoalToCartResponse(
                plan,
                selected,
                spent.setScale(2, RoundingMode.HALF_UP),
                remainingBudget,
                Math.round(proteinAccumulated * 10.0) / 10.0,
                dailyProtein,
                spent.compareTo(maxBudget) <= 0
        );
    }

    private static final java.util.Set<String> UNMATCHED_PANTRY_STAPLES = java.util.Set.of(
            "water", "tap water", "warm water", "cold water", "ice water", "hot water", "ice");

    private static final java.util.Map<String, java.util.List<String>> CULINARY_TOKEN_SYNONYMS = java.util.Map.ofEntries(
            java.util.Map.entry("egg", java.util.List.of("egg", "eggs")),
            java.util.Map.entry("eggs", java.util.List.of("egg", "eggs")),
            java.util.Map.entry("cheddar", java.util.List.of("cheese", "mozzarella", "cheddar")),
            java.util.Map.entry("cheese", java.util.List.of("cheese", "mozzarella", "paneer")),
            java.util.Map.entry("bell", java.util.List.of("capsicum", "tomato", "onion", "vegetable")),
            java.util.Map.entry("capsicum", java.util.List.of("capsicum", "pepper")),
            java.util.Map.entry("butter", java.util.List.of("butter", "ghee")),
            java.util.Map.entry("oil", java.util.List.of("oil", "sunflower", "mustard", "olive")),
            java.util.Map.entry("salt", java.util.List.of("salt")),
            java.util.Map.entry("pepper", java.util.List.of("pepper", "mirch")),
            java.util.Map.entry("onion", java.util.List.of("onion", "onions")),
            java.util.Map.entry("tomato", java.util.List.of("tomato", "tomatoes")),
            java.util.Map.entry("spinach", java.util.List.of("spinach", "palak")),
            java.util.Map.entry("coriander", java.util.List.of("coriander", "dhania")),
            java.util.Map.entry("milk", java.util.List.of("milk"))
    );

    private List<DishIngredientMatch> mapIngredients(
            Long storeId,
            List<DishIngredient> ingredients,
            boolean autoChecked,
            String dietaryPreference,
            String excludeAllergen) {
        if (ingredients == null) {
            return List.of();
        }
        List<DishIngredientMatch> result = new ArrayList<>();
        for (DishIngredient ing : ingredients) {
            String rawName = ing.name() == null ? "" : ing.name().trim().toLowerCase(java.util.Locale.ROOT);
            if (UNMATCHED_PANTRY_STAPLES.contains(rawName)) {
                result.add(new DishIngredientMatch(ing.name(), ing.quantityHint(), false, false, null, null));
                continue;
            }

            List<ProductMatchDto> rawCandidates = vectorSearch.searchFoodProducts(
                    storeId, ing.name(), dietaryPreference, excludeAllergen, 25);

            // Enforce lexical culinary relevance + base similarity floor BEFORE sponsored boost
            List<ProductMatchDto> relevant = rawCandidates.stream()
                    .filter(m -> isIngredientRelevant(rawName, m))
                    .sorted(Comparator
                            .comparingInt((ProductMatchDto m) -> lexicalHitScore(rawName, m)).reversed()
                            .thenComparingDouble(m -> m.baseSimilarity() + (m.sponsored() ? PgVectorSearchService.SPONSORED_COSINE_BOOST : 0.0))
                            .reversed())
                    .toList();

            ProductMatchDto primary = relevant.isEmpty() ? null : relevant.get(0);
            ProductMatchDto sponsoredSwap = relevant.stream()
                    .filter(ProductMatchDto::sponsored)
                    .filter(m -> primary == null || !m.sku().equals(primary.sku()))
                    .findFirst()
                    .orElse(null);

            result.add(new DishIngredientMatch(
                    ing.name(),
                    ing.quantityHint(),
                    ing.core(),
                    autoChecked && primary != null,
                    primary,
                    sponsoredSwap
            ));
        }
        return result;
    }

    static boolean isIngredientRelevant(String ingredientName, ProductMatchDto match) {
        return lexicalHitScore(ingredientName, match) > 0;
    }

    static int lexicalHitScore(String ingredientName, ProductMatchDto match) {
        String nameLow = match.name() != null ? match.name().toLowerCase(java.util.Locale.ROOT) : "";
        String catLow = match.category() != null ? match.category().toLowerCase(java.util.Locale.ROOT) : "";
        // Strip brand prefix tokens like "Eggoz" when matching eggs against milk/yogurt!
        String brandLow = match.brand() != null ? match.brand().toLowerCase(java.util.Locale.ROOT) : "";
        String nameNoBrand = (!brandLow.isEmpty() && nameLow.startsWith(brandLow + " "))
                ? nameLow.substring(brandLow.length() + 1)
                : nameLow;

        int score = 0;
        for (String tok : ingredientName.split("[^a-z0-9]+")) {
            if (tok.length() < 3 || "fresh".equals(tok) || "large".equals(tok) || "black".equals(tok)
                    || "red".equals(tok) || "green".equals(tok) || "bell".equals(tok) || "chopped".equals(tok)
                    || "diced".equals(tok) || "sliced".equals(tok) || "tbsp".equals(tok) || "tsp".equals(tok)) {
                continue;
            }
            // Reject "peanut butter" when looking for dairy "butter"
            if ("butter".equals(tok) && nameNoBrand.contains("peanut")) {
                continue;
            }
            // Reject sweets/chocolates/biscuits/snacks when looking for staple dairy milk/eggs/pepper/sugar
            if ("milk".equals(tok) && (catLow.contains("sweet") || catLow.contains("bakery")
                    || nameNoBrand.contains("chocolate") || nameNoBrand.contains("silk") || nameNoBrand.contains("cookie"))) {
                continue;
            }
            if ("sugar".equals(tok) && (nameNoBrand.contains("sugar-free") || nameNoBrand.contains("no-added-sugar")
                    || nameNoBrand.contains("zero sugar"))) {
                continue;
            }
            if ("pepper".equals(tok) && (catLow.contains("munchie") || catLow.contains("snack") || catLow.contains("tea"))) {
                continue;
            }
            List<String> variants = CULINARY_TOKEN_SYNONYMS.getOrDefault(tok, List.of(tok));
            for (String v : variants) {
                if (nameNoBrand.contains(v)) {
                    score += v.equals(tok) ? 2 : 1;
                    break;
                }
            }
        }
        return score;
    }
}

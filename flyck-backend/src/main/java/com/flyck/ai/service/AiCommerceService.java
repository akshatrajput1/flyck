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
            List<ProductMatchDto> matches = vectorSearch.searchStoreProducts(
                    storeId, ing.name(), dietaryPreference, excludeAllergen, 5);
            ProductMatchDto primary = matches.isEmpty() ? null : matches.get(0);
            ProductMatchDto sponsoredSwap = matches.stream()
                    .filter(ProductMatchDto::sponsored)
                    .filter(m -> primary == null || !m.sku().equals(primary.sku()))
                    .findFirst()
                    .orElse(null);

            result.add(new DishIngredientMatch(
                    ing.name(),
                    ing.quantityHint(),
                    ing.core(),
                    autoChecked,
                    primary,
                    sponsoredSwap
            ));
        }
        return result;
    }
}

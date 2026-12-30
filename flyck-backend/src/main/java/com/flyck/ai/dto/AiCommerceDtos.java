package com.flyck.ai.dto;

import java.math.BigDecimal;
import java.util.List;

public final class AiCommerceDtos {

    private AiCommerceDtos() {}

    public record DishIngredient(
            String name,
            String quantityHint,
            boolean core
            ) {}

    public record DishCartPlan(
            String dishName,
            int servings,
            List<DishIngredient> coreIngredients,
            List<DishIngredient> pantryStaples,
            String sourceMode
            ) {}

    public record GoalPlan(
            int days,
            String dietaryPreference,
            int dailyProteinTargetGrams,
            BigDecimal maxBudgetInr,
            List<String> excludedAllergens,
            String rawGoal
            ) {}

    public record ProductMatchDto(
            String sku,
            String name,
            String brand,
            String category,
            String unit,
            BigDecimal mrp,
            BigDecimal sellingPrice,
            double proteinGrams,
            String dietaryType,
            int availableStock,
            String imageUrl,
            boolean sponsored,
            String sponsorTag,
            double baseSimilarity,
            double finalScore
            ) {}

    public record DishIngredientMatch(
            String ingredientName,
            String quantityHint,
            boolean core,
            boolean autoChecked,
            ProductMatchDto primaryMatch,
            ProductMatchDto sponsoredSwap
            ) {}

    public record DishToCartResponse(
            DishCartPlan plan,
            List<DishIngredientMatch> coreItems,
            List<DishIngredientMatch> pantryItems
            ) {}

    public record KnapsackPackItem(
            String sku,
            String name,
            String unit,
            int packs,
            BigDecimal unitPrice,
            BigDecimal lineCost,
            double totalProteinGrams,
            String imageUrl,
            boolean sponsored,
            String sponsorTag
            ) {}

    public record GoalToCartResponse(
            GoalPlan plan,
            List<KnapsackPackItem> selectedItems,
            BigDecimal totalCostInr,
            BigDecimal remainingBudgetInr,
            double totalProteinGrams,
            double dailyProteinAchievedGrams,
            boolean budgetRespected
            ) {}
}

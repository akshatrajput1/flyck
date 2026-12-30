package com.flyck.ai.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.ai.dto.AiCommerceDtos.DishToCartResponse;
import com.flyck.ai.dto.AiCommerceDtos.GoalToCartResponse;
import com.flyck.ai.dto.AiCommerceDtos.ProductMatchDto;
import com.flyck.ai.service.AiCommerceService;
import com.flyck.ai.service.PgVectorSearchService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/ai")
@RequiredArgsConstructor
public class AiCommerceController {

    private final AiCommerceService aiCommerceService;
    private final PgVectorSearchService vectorSearchService;

    public record DishToCartRequest(
            @NotNull Long storeId,
            @Size(max = 500) String prompt,
            @Size(max = 500) String recipeUrl,
            @Size(max = 32) String dietaryPreference,
            @Size(max = 64) String excludeAllergen
            ) {}

    public record GoalToCartRequest(
            @NotNull Long storeId,
            @NotBlank @Size(max = 500) String prompt,
            java.math.BigDecimal budgetLimit
            ) {}

    @PostMapping("/dish-to-cart")
    public DishToCartResponse dishToCart(@Valid @RequestBody DishToCartRequest req) {
        return aiCommerceService.planDishToCart(
                req.storeId(), req.prompt(), req.recipeUrl(), req.dietaryPreference(), req.excludeAllergen());
    }

    @PostMapping("/goal-to-cart")
    public GoalToCartResponse goalToCart(@Valid @RequestBody GoalToCartRequest req) {
        if (req.budgetLimit() != null && req.budgetLimit().signum() <= 0) {
            throw new IllegalArgumentException("budgetLimit must be greater than 0");
        }
        return aiCommerceService.optimizeGoalToCart(req.storeId(), req.prompt(), req.budgetLimit());
    }

    @GetMapping("/search")
    public List<ProductMatchDto> semanticSearch(
            @RequestParam Long storeId,
            @RequestParam @Size(max = 200) String q,
            @RequestParam(required = false) @Size(max = 32) String diet,
            @RequestParam(required = false) @Size(max = 64) String excludeAllergen,
            @RequestParam(defaultValue = "8") @Min(1) @Max(50) int limit) {
        return vectorSearchService.searchStoreProducts(storeId, q, diet, excludeAllergen, limit);
    }
}

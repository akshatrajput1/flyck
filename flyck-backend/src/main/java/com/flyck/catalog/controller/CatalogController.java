package com.flyck.catalog.controller;

import java.math.BigDecimal;
import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.catalog.dto.CatalogDtos.CatalogSuggestResponse;
import com.flyck.catalog.dto.CatalogDtos.CategoryDepartmentDto;
import com.flyck.catalog.dto.CatalogDtos.PagedCatalogResponse;
import com.flyck.catalog.dto.CatalogDtos.ProductDetailResponse;
import com.flyck.catalog.service.CatalogQueryService;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping({"/api/catalog", "/api/v1/catalog"})
@RequiredArgsConstructor
public class CatalogController {

    private final CatalogQueryService catalogQueryService;

    @GetMapping("/categories")
    public List<CategoryDepartmentDto> getCategories(@RequestParam(defaultValue = "1") Long storeId) {
        return catalogQueryService.getCategoryTree(storeId);
    }

    @GetMapping("/products")
    public PagedCatalogResponse getProducts(
            @RequestParam(defaultValue = "1") Long storeId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "24") int size,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String subCategory,
            @RequestParam(required = false) String brand,
            @RequestParam(required = false) String dietary,
            @RequestParam(required = false) Boolean inStock,
            @RequestParam(required = false) Boolean hasDiscount,
            @RequestParam(required = false) Boolean highProtein,
            @RequestParam(required = false) BigDecimal priceMin,
            @RequestParam(required = false) BigDecimal priceMax,
            @RequestParam(defaultValue = "relevance") String sort,
            @RequestParam(required = false) String q) {
        return catalogQueryService.queryProducts(
                storeId, page, size, category, subCategory, brand, dietary,
                inStock, hasDiscount, highProtein, priceMin, priceMax, sort, q);
    }

    @GetMapping("/suggest")
    public CatalogSuggestResponse suggest(
            @RequestParam(defaultValue = "1") Long storeId,
            @RequestParam(defaultValue = "") String q) {
        return catalogQueryService.suggest(storeId, q);
    }

    @GetMapping("/products/{slugOrId}")
    public ProductDetailResponse getProductDetail(
            @RequestParam(defaultValue = "1") Long storeId,
            @PathVariable String slugOrId) {
        return catalogQueryService.getProductDetail(storeId, slugOrId);
    }
}

package com.flyck.store.controller;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.catalog.entity.Product;
import com.flyck.catalog.entity.Product.DietaryType;
import com.flyck.store.dto.StoreCatalogItemDto;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.service.GeofencingService;
import com.flyck.store.service.StoreCatalogService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/stores")
@RequiredArgsConstructor
public class StoreCatalogController {

    private final StoreCatalogService storeCatalogService;
    private final GeofencingService geofencingService;

    public record CreateDarkStoreRequest(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 160) String area,
            @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double latitude,
            @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double longitude,
            @NotNull @DecimalMin("0.5") @DecimalMax("50.0") Double serviceRadiusKm,
            @Size(max = 4000) String servicePolygonWkt,
            @DecimalMin("0.00") @DecimalMax("500.00") BigDecimal surgeFee,
            @Size(max = 120) String surgeReason
            ) {}

    public record UpsertProductRequest(
            @NotBlank @Size(max = 64) @Pattern(regexp = "^[A-Za-z0-9_-]+$") String sku,
            @NotBlank @Size(max = 180) String name,
            @Size(max = 100) String brand,
            @Size(max = 500) String description,
            @NotBlank @Size(max = 100) String category,
            @Size(max = 100) String subCategory,
            @NotBlank @Size(max = 60) String unit,
            @NotNull @DecimalMin("0.01") BigDecimal mrp,
            @NotNull @DecimalMin("0.01") BigDecimal sellingPrice,
            @DecimalMin("0.00") @DecimalMax("28.00") BigDecimal gstRate,
            DietaryType dietaryType,
            @DecimalMin("0.0") @DecimalMax("1000.0") Double proteinGrams,
            Integer calories,
            @Size(max = 250) String allergens,
            Boolean bestseller,
            @Size(max = 512)
            @Pattern(regexp = "^(https://|/catalog/|/api/v1/media/files/catalog/).*$",
                    message = "imageUrl must be an https:// URL or a /catalog/ path")
            String imageUrl
            ) {}

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public DarkStore createStore(@Valid @RequestBody CreateDarkStoreRequest req) {
        DarkStore store = DarkStore.builder()
                .name(req.name().trim())
                .area(req.area().trim())
                .latitude(req.latitude())
                .longitude(req.longitude())
                .serviceRadiusKm(req.serviceRadiusKm())
                .servicePolygonWkt(req.servicePolygonWkt())
                .surgeFee(req.surgeFee() != null ? req.surgeFee() : BigDecimal.ZERO)
                .surgeReason(req.surgeReason())
                .active(true)
                .open(true)
                .build();
        return storeCatalogService.createDarkStore(store);
    }

    @PostMapping("/products")
    @PreAuthorize("hasRole('ADMIN')")
    public Product createProduct(@Valid @RequestBody UpsertProductRequest req) {
        Product product = Product.builder()
                .sku(req.sku().trim().toUpperCase())
                .name(req.name().trim())
                .brand(req.brand())
                .description(req.description())
                .category(req.category().trim())
                .subCategory(req.subCategory())
                .unit(req.unit().trim())
                .mrp(req.mrp())
                .sellingPrice(req.sellingPrice())
                .gstRate(req.gstRate() != null ? req.gstRate() : new BigDecimal("5.00"))
                .dietaryType(req.dietaryType() != null ? req.dietaryType() : DietaryType.NA)
                .proteinGrams(req.proteinGrams() != null ? req.proteinGrams() : 0.0)
                .calories(req.calories() != null ? Math.max(0, req.calories()) : 0)
                .allergens(req.allergens() != null ? req.allergens() : "")
                .bestseller(Boolean.TRUE.equals(req.bestseller()))
                .imageUrl(req.imageUrl())
                .dataSource("ADMIN_IMPORT")
                .build();
        return storeCatalogService.createOrUpdateProduct(product);
    }

    @GetMapping("/nearest")
    public ResponseEntity<?> getNearestStore(@RequestParam double lat, @RequestParam double lng) {
        try {
            DarkStore store = storeCatalogService.findNearestServiceableStore(lat, lng);
            double distanceKm = Math.round(
                    storeCatalogService.calculateDistanceKm(lat, lng, store.getLatitude(), store.getLongitude()) * 100.0
            ) / 100.0;
            boolean polygonMatched = geofencingService.isPinInsideStorePolygon(store, lat, lng);
            return ResponseEntity.ok(Map.of(
                    "store", store,
                    "distanceKm", distanceKm,
                    "estimatedDeliveryMinutes", Math.max(8, (int) Math.ceil(distanceKm * 4)),
                    "polygonMatched", polygonMatched,
                    "postGisActive", geofencingService.isPostGisEnabled(),
                    "servicePolygon", geofencingService.extractPolygonLatLng(store)
            ));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/{storeId}/catalog")
    public List<StoreCatalogItemDto> getCatalog(
            @PathVariable Long storeId,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String sort) {
        return storeCatalogService.getStoreCatalog(storeId, q, category, sort);
    }
}

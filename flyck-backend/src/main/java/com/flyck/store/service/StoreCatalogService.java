package com.flyck.store.service;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flyck.ai.service.PgVectorSearchService;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.entity.Product.DietaryType;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.common.tx.AfterCommit;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.store.dto.StoreCatalogItemDto;
import com.flyck.store.dto.StoreCatalogItemDto.BatchOptionDto;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class StoreCatalogService {

    private final DarkStoreRepository darkStoreRepo;
    private final ProductRepository productRepo;
    private final StoreInventoryRepository inventoryRepo;
    private final InventoryBatchRepository batchRepo;
    private final GeofencingService geofencingService;
    private final StringRedisTemplate redisTemplate;
    private final PgVectorSearchService vectorSearchService;

    @Transactional
    public DarkStore createDarkStore(DarkStore store) {
        if (store.getActive() == null) {
            store.setActive(true);
        }
        if (store.getOpen() == null) {
            store.setOpen(true);
        }
        DarkStore saved = darkStoreRepo.save(store);
        geofencingService.syncStorePolygon(saved);
        return saved;
    }

    @Transactional
    public Product createOrUpdateProduct(Product product) {
        Product saved = productRepo.findBySku(product.getSku())
                .map(existing -> {
                    existing.setName(product.getName());
                    existing.setBrand(product.getBrand());
                    existing.setDescription(product.getDescription());
                    existing.setCategory(product.getCategory());
                    if (product.getCategorySlug() != null) {
                        existing.setCategorySlug(product.getCategorySlug());
                    }
                    if (product.getSubCategory() != null) {
                        existing.setSubCategory(product.getSubCategory());
                    }
                    if (product.getSubCategorySlug() != null) {
                        existing.setSubCategorySlug(product.getSubCategorySlug());
                    }
                    if (product.getVariantGroupId() != null) {
                        existing.setVariantGroupId(product.getVariantGroupId());
                    }
                    if (product.getUnitPriceLabel() != null) {
                        existing.setUnitPriceLabel(product.getUnitPriceLabel());
                    }
                    existing.setUnit(product.getUnit());
                    existing.setMrp(product.getMrp());
                    existing.setSellingPrice(product.getSellingPrice());
                    existing.setDietaryType(product.getDietaryType() != null ? product.getDietaryType() : DietaryType.NA);
                    existing.setBestseller(Boolean.TRUE.equals(product.getBestseller()));
                    if (product.getImageUrl() != null) {
                        existing.setImageUrl(product.getImageUrl());
                    }
                    if (product.getGstRate() != null) {
                        existing.setGstRate(product.getGstRate());
                    }
                    if (product.getProteinGrams() != null && product.getProteinGrams() > 0) {
                        existing.setProteinGrams(product.getProteinGrams());
                    }
                    if (product.getCarbsGrams() != null && product.getCarbsGrams() > 0) {
                        existing.setCarbsGrams(product.getCarbsGrams());
                    }
                    if (product.getFatGrams() != null && product.getFatGrams() > 0) {
                        existing.setFatGrams(product.getFatGrams());
                    }
                    if (product.getCalories() != null && product.getCalories() > 0) {
                        existing.setCalories(product.getCalories());
                    }
                    if (product.getAllergens() != null) {
                        existing.setAllergens(product.getAllergens());
                    }
                    if (product.getIsSponsored() != null) {
                        existing.setIsSponsored(product.getIsSponsored());
                    }
                    if (product.getSponsorTag() != null) {
                        existing.setSponsorTag(product.getSponsorTag());
                    }
                    return productRepo.save(existing);
                })
                .orElseGet(() -> productRepo.save(product));
        AfterCommit.run(() -> {
            try {
                vectorSearchService.upsertProductEmbedding(saved);
            } catch (RuntimeException ex) {
                log.warn("Deferred product embedding upsert skipped for SKU {}: {}", saved.getSku(), ex.getMessage());
            }
        });
        return saved;
    }

    private record StoreDistance(DarkStore store, double distanceKm) {}

    public DarkStore findNearestServiceableStore(double userLat, double userLng) {
        return geofencingService.findContainingOpenStore(userLat, userLng)
                .or(() -> darkStoreRepo.findByActiveTrue().stream()
                        .filter(store -> !Boolean.FALSE.equals(store.getOpen()))
                        .map(store -> new StoreDistance(
                                store,
                                calculateDistanceKm(userLat, userLng, store.getLatitude(), store.getLongitude())))
                        .filter(sd -> sd.distanceKm() <= sd.store().getServiceRadiusKm())
                        .min(Comparator.comparingDouble(StoreDistance::distanceKm))
                        .map(StoreDistance::store))
                .orElseThrow(() -> new IllegalStateException("Sorry, Flyck does not deliver to this location yet!"));
    }

    public List<StoreCatalogItemDto> getStoreCatalog(Long storeId, String query, String category, String sort) {
        Map<String, StoreInventory> inventoryMap = inventoryRepo.findByStoreId(storeId).stream()
                .collect(Collectors.toMap(StoreInventory::getSku, inv -> inv, (existing, duplicate) -> existing));

        if (inventoryMap.isEmpty()) {
            return List.of();
        }

        List<Product> products = productRepo.findBySkuIn(inventoryMap.keySet());
        Map<String, Integer> liveStockBySku = resolveLiveStockBatch(storeId, products, inventoryMap);
        Map<String, java.math.BigDecimal> priceBySku = products.stream()
                .collect(Collectors.toMap(Product::getSku, p -> p.getSellingPrice() != null ? p.getSellingPrice() : java.math.BigDecimal.ZERO, (a, b) -> a));
        Map<String, List<BatchOptionDto>> batchesBySku = batchRepo
                .findByStoreIdAndSkuInAndAvailableQuantityGreaterThanAndExpiryDateGreaterThanEqualOrderByExpiryDateAsc(
                        storeId, inventoryMap.keySet(), 0, java.time.LocalDate.now())
                .stream()
                .collect(Collectors.groupingBy(
                        InventoryBatch::getSku,
                        Collectors.mapping(b -> {
                            Integer pct = b.effectiveClearancePct();
                            java.math.BigDecimal basePrice = priceBySku.get(b.getSku());
                            java.math.BigDecimal clearancePrice = (pct != null && basePrice != null)
                                    ? InventoryBatch.applyClearance(basePrice, pct) : null;
                            return new BatchOptionDto(
                                    b.getId(),
                                    b.getBatchCode(),
                                    b.getExpiryDate(),
                                    b.getRipenessTag(),
                                    b.computeFreshnessLabel(),
                                    b.getAvailableQuantity(),
                                    pct,
                                    clearancePrice
                            );
                        }, Collectors.toList())
                ));

        String normalizedQuery = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        String normalizedCategory = category != null ? category.trim() : "";

        Stream<StoreCatalogItemDto> stream = products.stream()
                .filter(p -> normalizedCategory.isEmpty()
                        || "ALL".equalsIgnoreCase(normalizedCategory)
                        || p.getCategory().equalsIgnoreCase(normalizedCategory))
                .filter(p -> normalizedQuery.isEmpty()
                        || p.getName().toLowerCase(Locale.ROOT).contains(normalizedQuery)
                        || p.getCategory().toLowerCase(Locale.ROOT).contains(normalizedQuery)
                        || (p.getBrand() != null && p.getBrand().toLowerCase(Locale.ROOT).contains(normalizedQuery))
                        || p.getSku().toLowerCase(Locale.ROOT).contains(normalizedQuery))
                .map(product -> {
                    StoreInventory inv = inventoryMap.get(product.getSku());
                    int stock = liveStockBySku.getOrDefault(product.getSku(), inv.getAvailableStock());
                    return new StoreCatalogItemDto(
                            storeId,
                            product.getSku(),
                            product.getName(),
                            product.getBrand(),
                            product.getDescription(),
                            product.getCategory(),
                            product.getUnit(),
                            product.getMrp(),
                            product.getSellingPrice(),
                            product.getDiscountPercent(),
                            product.getDietaryType() != null ? product.getDietaryType() : DietaryType.NA,
                            Boolean.TRUE.equals(product.getBestseller()),
                            inv.getBinLocation(),
                            stock,
                            stock > 0,
                            product.getImageUrl(),
                            product.getGstRate(),
                            product.getProteinGrams() != null ? product.getProteinGrams() : 0.0,
                            product.getCalories() != null ? product.getCalories() : 0,
                            product.getAllergens() != null ? product.getAllergens() : "",
                            Boolean.TRUE.equals(product.getIsSponsored()),
                            product.getSponsorTag(),
                            batchesBySku.getOrDefault(product.getSku(), List.of())
                    );
                });

        if ("PRICE_ASC".equalsIgnoreCase(sort)) {
            stream = stream.sorted(Comparator.comparing(StoreCatalogItemDto::sellingPrice));
        } else if ("PRICE_DESC".equalsIgnoreCase(sort)) {
            stream = stream.sorted(Comparator.comparing(StoreCatalogItemDto::sellingPrice).reversed());
        } else if ("DISCOUNT".equalsIgnoreCase(sort)) {
            stream = stream.sorted(Comparator.comparingInt(StoreCatalogItemDto::discountPercent).reversed());
        } else {
            stream = stream.sorted(Comparator.comparing(StoreCatalogItemDto::bestseller).reversed()
                    .thenComparing(StoreCatalogItemDto::name));
        }

        return stream.toList();
    }

    private Map<String, Integer> resolveLiveStockBatch(
            Long storeId,
            List<Product> products,
            Map<String, StoreInventory> inventoryMap) {
        List<String> keys = products.stream()
                .map(p -> "stock:" + storeId + ":" + p.getSku())
                .toList();

        List<String> cachedValues = keys.isEmpty()
                ? List.of()
                : redisTemplate.opsForValue().multiGet(keys);

        Map<String, Integer> result = new HashMap<>(products.size());
        for (int i = 0; i < products.size(); i++) {
            String sku = products.get(i).getSku();
            int fallback = inventoryMap.get(sku).getAvailableStock();
            String cached = (cachedValues != null && i < cachedValues.size()) ? cachedValues.get(i) : null;
            result.put(sku, parseStockOrFallback(cached, fallback));
        }
        return result;
    }

    private int parseStockOrFallback(String cached, int fallback) {
        if (cached == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(cached);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    public double calculateDistanceKm(double lat1, double lon1, double lat2, double lon2) {
        final double R = 6371.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        a = Math.max(0.0, Math.min(1.0, a));
        return R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}

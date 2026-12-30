package com.flyck.catalog.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.flyck.catalog.entity.Product;

public interface ProductRepository extends JpaRepository<Product, Long> {

    Optional<Product> findBySku(String sku);

    Optional<Product> findBySlug(String slug);

    List<Product> findByVariantGroupIdOrderBySellingPriceAsc(String variantGroupId);

    List<Product> findBySkuIn(Collection<String> skus);

    List<Product> findTop10ByNameContainingIgnoreCaseOrderByNameAsc(String namePart);
}

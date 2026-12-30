package com.flyck.catalog.entity;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(
        name = "products",
        indexes = {
            @Index(name = "idx_products_cat_slug", columnList = "categorySlug"),
            @Index(name = "idx_products_subcat_slug", columnList = "subCategorySlug"),
            @Index(name = "idx_products_brand", columnList = "brand"),
            @Index(name = "idx_products_variant_group", columnList = "variantGroupId"),
            @Index(name = "idx_products_slug", columnList = "slug")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotBlank
    @Column(nullable = false, unique = true)
    private String sku;

    @Column(unique = true)
    private String slug;

    @NotBlank
    @Column(nullable = false)
    private String name;

    private String brand;

    @Column(length = 500)
    private String description;

    @NotBlank
    @Column(nullable = false)
    private String category;

    private String categorySlug;

    private String subCategory;

    private String subCategorySlug;

    private String variantGroupId;

    @NotBlank
    @Column(nullable = false)
    private String unit;

    private String unitPriceLabel;

    @NotNull
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal mrp;

    @NotNull
    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal sellingPrice;

    @Column(precision = 5, scale = 2)
    @Builder.Default
    private BigDecimal gstRate = new BigDecimal("5.00");

    @Enumerated(EnumType.STRING)
    @Builder.Default
    private DietaryType dietaryType = DietaryType.NA;

    @Builder.Default
    private Double proteinGrams = 0.0;

    @Builder.Default
    private Double carbsGrams = 0.0;

    @Builder.Default
    private Double fatGrams = 0.0;

    @Builder.Default
    private Integer calories = 0;

    @Column(length = 250)
    @Builder.Default
    private String allergens = "";

    @Builder.Default
    private Boolean isSponsored = false;

    private String sponsorTag;

    @Builder.Default
    private Boolean bestseller = false;

    @Builder.Default
    private Boolean active = true;

    private String gtinBarcode;

    @Builder.Default
    private String dataSource = "DEMO_SEED"; // DEMO_SEED | OPEN_FOOD_FACTS | ADMIN_IMPORT

    private String imageUrl;

    @Column(length = 255)
    private String imageKey;

    @Column(length = 64)
    private String imageSource;

    @Column(length = 128)
    private String imageLicense;

    @Column(length = 512)
    private String imageAttribution;

    @Column(length = 140)
    private String shortHighlight;

    @Column(precision = 10, scale = 3)
    private BigDecimal unitValue;

    @Column(length = 16)
    private String unitLabel;

    @Column(length = 48)
    private String packSizeDisplay;

    @Column(columnDefinition = "TEXT")
    private String ingredients;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String nutritionInfo;

    @Column(length = 64)
    private String shelfLife;

    @Column(length = 128)
    private String storageInfo;

    @Column(length = 64)
    private String countryOfOrigin;

    @PrePersist
    @PreUpdate
    void normalizeSlugs() {
        if ((this.slug == null || this.slug.isBlank()) && this.sku != null) {
            this.slug = toSlug((this.name != null ? this.name + "-" : "") + this.sku);
        }
        if ((this.categorySlug == null || this.categorySlug.isBlank()) && this.category != null) {
            this.categorySlug = toSlug(this.category);
        }
        if ((this.subCategorySlug == null || this.subCategorySlug.isBlank()) && this.subCategory != null) {
            this.subCategorySlug = toSlug(this.subCategory);
        }
        if (this.active == null) {
            this.active = true;
        }
    }

    public static String toSlug(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.toLowerCase(java.util.Locale.ROOT)
                .replaceAll("&", " and ")
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
    }

    public int getDiscountPercent() {
        if (mrp == null || sellingPrice == null || mrp.compareTo(BigDecimal.ZERO) <= 0
                || mrp.compareTo(sellingPrice) <= 0) {
            return 0;
        }
        return mrp.subtract(sellingPrice)
                .multiply(BigDecimal.valueOf(100))
                .divide(mrp, 0, RoundingMode.HALF_UP)
                .intValue();
    }

    public enum DietaryType {
        VEG, NON_VEG, EGG, VEGAN, NA
    }
}

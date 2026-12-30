package com.flyck.common.config;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.flyck.ai.service.PgVectorSearchService;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.entity.Product.DietaryType;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Component
@Order(2)
@ConditionalOnProperty(name = "flyck.seed.catalog", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
@Slf4j
public class CatalogSeeder implements CommandLineRunner {

    private final ProductRepository productRepo;
    private final DarkStoreRepository storeRepo;
    private final JdbcTemplate jdbcTemplate;
    private final PgVectorSearchService vectorSearchService;
    private final StringRedisTemplate redisTemplate;

    private record VariantSpec(String unit, String unitLabelSuffix, double priceFactor, double macroFactor) {}

    private record DeptSpec(
            String name,
            String slug,
            String[] subCategories,
            String[] brands,
            String[] baseItems,
            DietaryType defaultDiet,
            double basePrice,
            double gstRate,
            double proteinG,
            double carbsG,
            double fatG,
            int calories,
            String allergens,
            String packFamily) {}

    @Override
    public void run(String... args) {
        long existingCount = productRepo.count();
        if (existingCount >= 1200) {
            log.info("CatalogSeeder skipped: {} products already seeded.", existingCount);
            return;
        }

        DarkStore store1 = storeRepo.findAll().stream().findFirst().orElse(null);
        if (store1 == null) {
            return;
        }

        long startMs = System.currentTimeMillis();
        List<DeptSpec> depts = buildDepartments();
        List<ProductRow> rows = new ArrayList<>(1600);

        int globalIdx = 0;
        for (int d = 0; d < depts.size(); d++) {
            DeptSpec dept = depts.get(d);
            String deptImage = "/catalog/dept-" + dept.slug() + ".svg";

            for (int s = 0; s < dept.subCategories().length; s++) {
                String subCat = dept.subCategories()[s];
                String subSlug = Product.toSlug(subCat);

                // 5 base products x 3 pack variants = 15 SKUs per subcategory -> ~1,500 SKUs across 100 subcategories
                for (int b = 0; b < 5; b++) {
                    String baseName = dept.baseItems()[(s * 5 + b) % dept.baseItems().length];
                    String brand = dept.brands()[(d + s + b) % dept.brands().length];
                    String variantGroupId = String.format("VG-%02d-%02d-%02d", d + 1, s + 1, b + 1);
                    VariantSpec[] variants = variantsForFamily(dept.packFamily());

                    double baseMrp = Math.max(18.0, Math.round(dept.basePrice() * (0.85 + ((s + b) % 5) * 0.16)));

                    for (int v = 0; v < variants.length; v++) {
                        globalIdx++;
                        VariantSpec vs = variants[v];
                        String sku = String.format("FLY-%02d-%02d-%02d-%d", d + 1, s + 1, b + 1, v + 1);
                        String fullName = brand + " " + baseName + (v == 2 ? " Value Pack" : "");
                        String slug = Product.toSlug(fullName + "-" + vs.unit() + "-" + sku);

                        double mrpVal = Math.max(12.0, Math.round(baseMrp * vs.priceFactor()));
                        boolean hasDiscount = (globalIdx % 3 != 0);
                        double discountPct = hasDiscount ? (6 + (globalIdx % 19)) : 0;
                        double sellVal = Math.max(10.0, Math.round(mrpVal * (1.0 - discountPct / 100.0)));

                        boolean sponsored = (globalIdx % 17 == 0);
                        String sponsorTag = sponsored ? "Sponsored" : null;
                        boolean bestseller = (globalIdx % 7 == 0);

                        double protein = Math.round(dept.proteinG() * vs.macroFactor() * 10.0) / 10.0;
                        double carbs = Math.round(dept.carbsG() * vs.macroFactor() * 10.0) / 10.0;
                        double fat = Math.round(dept.fatG() * vs.macroFactor() * 10.0) / 10.0;
                        int kcal = (int) Math.round(dept.calories() * vs.macroFactor());

                        String unitPriceLabel = computeUnitPriceLabel(sellVal, vs.unitLabelSuffix());
                        String bin = String.format("%c%d-%02d", 'A' + (d % 8), (s % 4) + 1, (b * 3 + v) + 1);

                        int stock = (globalIdx % 47 == 0) ? 0 : ((globalIdx % 23 == 0) ? 3 : 18 + (globalIdx % 35));

                        rows.add(new ProductRow(
                                sku, slug, fullName, brand,
                                fullName + " (" + vs.unit() + ") — sourced fresh for 10-min delivery in " + subCat,
                                dept.name(), dept.slug(), subCat, subSlug,
                                variantGroupId, vs.unit(), unitPriceLabel,
                                BigDecimal.valueOf(mrpVal).setScale(2, RoundingMode.HALF_UP),
                                BigDecimal.valueOf(sellVal).setScale(2, RoundingMode.HALF_UP),
                                BigDecimal.valueOf(dept.gstRate()).setScale(2, RoundingMode.HALF_UP),
                                dept.defaultDiet().name(),
                                protein, carbs, fat, kcal,
                                dept.allergens(), sponsored, sponsorTag, bestseller, deptImage,
                                bin, stock
                        ));
                    }
                }
            }
        }

        // Update existing 16 seeded SKUs so they carry full subCategory/slug metadata too
        jdbcTemplate.update("""
            UPDATE products
            SET slug = COALESCE(slug, LOWER(REGEXP_REPLACE(name || '-' || sku, '[^a-zA-Z0-9]+', '-', 'g'))),
                category_slug = COALESCE(category_slug, LOWER(REGEXP_REPLACE(category, '[^a-zA-Z0-9]+', '-', 'g'))),
                sub_category = COALESCE(sub_category, category),
                sub_category_slug = COALESCE(sub_category_slug, LOWER(REGEXP_REPLACE(category, '[^a-zA-Z0-9]+', '-', 'g'))),
                active = COALESCE(active, true)
            """);

        // Batch upsert products
        String productSql = """
            INSERT INTO products (
                sku, slug, name, brand, description, category, category_slug, sub_category, sub_category_slug,
                variant_group_id, unit, unit_price_label, mrp, selling_price, gst_rate, dietary_type,
                protein_grams, carbs_grams, fat_grams, calories, allergens, is_sponsored, sponsor_tag,
                bestseller, active, image_url
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true, ?)
            ON CONFLICT (sku) DO UPDATE SET
                slug = EXCLUDED.slug,
                category_slug = EXCLUDED.category_slug,
                sub_category = EXCLUDED.sub_category,
                sub_category_slug = EXCLUDED.sub_category_slug,
                variant_group_id = EXCLUDED.variant_group_id,
                unit_price_label = EXCLUDED.unit_price_label,
                carbs_grams = EXCLUDED.carbs_grams,
                fat_grams = EXCLUDED.fat_grams,
                image_url = EXCLUDED.image_url,
                active = true
            """;

        jdbcTemplate.batchUpdate(productSql, rows, 250, (ps, r) -> {
            ps.setString(1, r.sku());
            ps.setString(2, r.slug());
            ps.setString(3, r.name());
            ps.setString(4, r.brand());
            ps.setString(5, r.description());
            ps.setString(6, r.category());
            ps.setString(7, r.categorySlug());
            ps.setString(8, r.subCategory());
            ps.setString(9, r.subCategorySlug());
            ps.setString(10, r.variantGroupId());
            ps.setString(11, r.unit());
            ps.setString(12, r.unitPriceLabel());
            ps.setBigDecimal(13, r.mrp());
            ps.setBigDecimal(14, r.sellingPrice());
            ps.setBigDecimal(15, r.gstRate());
            ps.setString(16, r.dietaryType());
            ps.setDouble(17, r.proteinG());
            ps.setDouble(18, r.carbsG());
            ps.setDouble(19, r.fatG());
            ps.setInt(20, r.calories());
            ps.setString(21, r.allergens());
            ps.setBoolean(22, r.sponsored());
            ps.setString(23, r.sponsorTag());
            ps.setBoolean(24, r.bestseller());
            ps.setString(25, r.imageUrl());
        });

        Timestamp nowTs = Timestamp.valueOf(LocalDateTime.now());
        String invSql = """
            INSERT INTO store_inventory (
                store_id, sku, product_name, bin_location, available_stock, reserved_stock,
                damaged_stock, reorder_level, reorder_quantity, restock_status, version, updated_at
            ) VALUES (?, ?, ?, ?, ?, 0, 0, 5, 20, 'IDLE', 0, ?)
            ON CONFLICT (store_id, sku) DO NOTHING
            """;

        jdbcTemplate.batchUpdate(invSql, rows, 250, (ps, r) -> {
            ps.setLong(1, store1.getId());
            ps.setString(2, r.sku());
            ps.setString(3, r.name());
            ps.setString(4, r.bin());
            ps.setInt(5, r.stock());
            ps.setTimestamp(6, nowTs);
        });

        // Two freshness batches per SKU
        Date eatTodayDate = Date.valueOf(LocalDate.now().plusDays(1));
        Date threeDayDate = Date.valueOf(LocalDate.now().plusDays(3));
        Date longShelfDate = Date.valueOf(LocalDate.now().plusDays(45));

        String batchSql = """
            INSERT INTO inventory_batches (
                store_id, sku, batch_code, expiry_date, ripeness_tag, available_quantity, reserved_quantity, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, 0, ?)
            ON CONFLICT (store_id, sku, expiry_date, ripeness_tag) DO NOTHING
            """;

        List<BatchRow> batchRows = new ArrayList<>(rows.size() * 2);
        for (int i = 0; i < rows.size(); i++) {
            ProductRow r = rows.get(i);
            if (r.stock() <= 0) {
                continue;
            }
            int firstQty = Math.max(1, r.stock() / 3);
            int secondQty = Math.max(1, r.stock() - firstQty);
            boolean perishable = r.categorySlug().contains("vegetables")
                    || r.categorySlug().contains("dairy")
                    || r.categorySlug().contains("meat")
                    || r.categorySlug().contains("bakery");
            batchRows.add(new BatchRow(
                    store1.getId(), r.sku(), r.sku() + "-B1",
                    perishable ? eatTodayDate : threeDayDate,
                    perishable ? "Eat today" : "Best within 3 days",
                    firstQty
            ));
            batchRows.add(new BatchRow(
                    store1.getId(), r.sku(), r.sku() + "-B2",
                    perishable ? threeDayDate : longShelfDate,
                    perishable ? "Best within 3 days" : "Long shelf life",
                    secondQty
            ));
        }

        jdbcTemplate.batchUpdate(batchSql, batchRows, 300, (ps, b) -> {
            ps.setLong(1, b.storeId());
            ps.setString(2, b.sku());
            ps.setString(3, b.batchCode());
            ps.setDate(4, b.expiryDate());
            ps.setString(5, b.ripenessTag());
            ps.setInt(6, b.qty());
            ps.setTimestamp(7, nowTs);
        });

        vectorSearchService.syncAllProductEmbeddings();
        try {
            redisTemplate.delete("catalog:categories:" + store1.getId());
        } catch (Exception ignored) {
            // redis optional during seed
        }

        long elapsed = System.currentTimeMillis() - startMs;
        log.info("CatalogSeeder populated {} SKUs across {} departments in {} ms.", rows.size(), depts.size(), elapsed);
    }

    private record ProductRow(
            String sku, String slug, String name, String brand, String description,
            String category, String categorySlug, String subCategory, String subCategorySlug,
            String variantGroupId, String unit, String unitPriceLabel,
            BigDecimal mrp, BigDecimal sellingPrice, BigDecimal gstRate, String dietaryType,
            double proteinG, double carbsG, double fatG, int calories,
            String allergens, boolean sponsored, String sponsorTag, boolean bestseller,
            String imageUrl, String bin, int stock) {}

    private record BatchRow(Long storeId, String sku, String batchCode, Date expiryDate, String ripenessTag, int qty) {}

    private VariantSpec[] variantsForFamily(String family) {
        return switch (family) {
            case "LIQUID" -> new VariantSpec[]{
                new VariantSpec("250 ml", "250ml", 0.55, 0.5),
                new VariantSpec("500 ml", "500ml", 1.0, 1.0),
                new VariantSpec("1 L", "1L", 1.85, 2.0)
            };
            case "PACK" -> new VariantSpec[]{
                new VariantSpec("Pack of 1", "1pc", 1.0, 1.0),
                new VariantSpec("Pack of 2", "2pc", 1.88, 2.0),
                new VariantSpec("Pack of 4", "4pc", 3.55, 4.0)
            };
            case "GRAIN" -> new VariantSpec[]{
                new VariantSpec("500 g", "500g", 0.55, 0.5),
                new VariantSpec("1 kg", "1kg", 1.0, 1.0),
                new VariantSpec("5 kg", "5kg", 4.6, 5.0)
            };
            default -> new VariantSpec[]{
                new VariantSpec("200 g", "200g", 0.58, 0.5),
                new VariantSpec("500 g", "500g", 1.0, 1.0),
                new VariantSpec("1 kg", "1kg", 1.85, 2.0)
            };
        };
    }

    private String computeUnitPriceLabel(double price, String unitSuffix) {
        return switch (unitSuffix) {
            case "200g" -> String.format(Locale.ROOT, "₹%.0f/100g", price / 2.0);
            case "500g" -> String.format(Locale.ROOT, "₹%.0f/100g", price / 5.0);
            case "1kg" -> String.format(Locale.ROOT, "₹%.0f/kg", price);
            case "5kg" -> String.format(Locale.ROOT, "₹%.0f/kg", price / 5.0);
            case "250ml" -> String.format(Locale.ROOT, "₹%.0f/100ml", price / 2.5);
            case "500ml" -> String.format(Locale.ROOT, "₹%.0f/L", price * 2.0);
            case "1L" -> String.format(Locale.ROOT, "₹%.0f/L", price);
            case "2pc" -> String.format(Locale.ROOT, "₹%.0f/pc", price / 2.0);
            case "4pc" -> String.format(Locale.ROOT, "₹%.0f/pc", price / 4.0);
            default -> String.format(Locale.ROOT, "₹%.0f/unit", price);
        };
    }

    private List<DeptSpec> buildDepartments() {
        return List.of(
                new DeptSpec("Vegetables & Fruits", "vegetables-and-fruits",
                        new String[]{"Fresh Daily", "Exotic Produce", "Herbs & Seasonings", "Cuts & Sprouts", "Organic Greens"},
                        new String[]{"Flyck Fresh", "Organik Farm", "Sahyadri Farms", "Nature's Basket"},
                        new String[]{"Hybrid Red Tomatoes", "Nashik Red Onions", "Baby Potatoes", "Avocado Hass", "Coriander Bunch", "Green Peas", "Sweet Corn", "Baby Spinach", "Broccoli Florets", "Alphonso Mangoes"},
                        DietaryType.VEGAN, 42, 0, 2.5, 9.0, 0.3, 48, "", "WEIGHT"),
                new DeptSpec("Dairy, Bread & Eggs", "dairy-bread-and-eggs",
                        new String[]{"Milk", "Curd & Yogurt", "Paneer & Tofu", "Butter & Cheese", "Breads & Eggs"},
                        new String[]{"Amul", "Mother Dairy", "Epigamia", "Britannia", "Eggoz"},
                        new String[]{"Taaza Toned Milk", "Full Cream Gold Milk", "Malai Fresh Paneer", "High Protein Greek Yogurt", "Whole Wheat Bread", "Pasteurized Table Butter", "Mozzarella Cheese Cubes", "Farm Fresh White Eggs", "Multigrain Loaf", "Probiotic Curd"},
                        DietaryType.VEG, 62, 5, 22.0, 18.0, 12.0, 268, "DAIRY", "LIQUID"),
                new DeptSpec("Atta, Rice & Dal", "atta-rice-and-dal",
                        new String[]{"Wheat & Atta", "Basmati & Daily Rice", "Dals & Pulses", "Millets & Flours", "Poha & Sooji"},
                        new String[]{"Aashirvaad", "Tata Sampann", "India Gate", "Fortune", "24 Mantra"},
                        new String[]{"Sharbati Whole Wheat Atta", "Royal Basmati Rice", "Unpolished Toor Dal", "Moong Dal Chilka", "Ragi Millet Flour", "Chana Dal", "Kolam Daily Rice", "Thick Poha", "Roasted Bombay Sooji", "Rajma Chitra"},
                        DietaryType.VEGAN, 118, 5, 48.0, 320.0, 5.0, 1520, "GLUTEN", "GRAIN"),
                new DeptSpec("Masala, Oil & More", "masala-oil-and-more",
                        new String[]{"Cooking Oils", "Pure Ghee", "Whole & Powdered Spices", "Salt, Sugar & Jaggery", "Dry Fruits & Nuts"},
                        new String[]{"Fortune", "Tata", "Everest", "MDH", "Happilo"},
                        new String[]{"Sunlite Sunflower Oil", "Kachi Ghani Mustard Oil", "Cow Desi Ghee", "Kashmiri Mirch Powder", "Turmeric Haldi Powder", "Iodized Crystal Salt", "Organic Jaggery Powder", "California Almonds", "Roasted Cashews", "Garam Masala"},
                        DietaryType.VEGAN, 145, 5, 8.0, 24.0, 42.0, 490, "", "WEIGHT"),
                new DeptSpec("Munchies & Chips", "munchies-and-chips",
                        new String[]{"Potato Chips", "Namkeen & Bhujia", "Popcorn & Puffs", "Roasted Snacks", "Nachos & Dips"},
                        new String[]{"Lay's", "Haldiram's", "Kurkure", "Bikaji", "Doritos"},
                        new String[]{"Magic Masala Chips", "Aloo Bhujia", "Masala Munch", "Butter Act II Popcorn", "Roasted Makhana", "Cheese Nachos", "Khatta Meetha Mix", "Salted Peanuts", "Baked Ragi Chips", "Salsa Dip"},
                        DietaryType.VEG, 35, 12, 4.0, 38.0, 14.0, 295, "", "PACK"),
                new DeptSpec("Cold Drinks & Juices", "cold-drinks-and-juices",
                        new String[]{"Soft Drinks", "Fruit Juices", "Energy Drinks", "Soda & Mixers", "Lassi & Buttermilk"},
                        new String[]{"Coca-Cola", "Paper Boat", "Real", "Tropicana", "Red Bull"},
                        new String[]{"Sparkling Cola", "Aamras Mango Drink", "Mixed Fruit Juice", "Sugar-Free Energy", "Club Soda", "Punjabi Sweet Lassi", "Masala Chaas", "Tender Coconut Water", "Ginger Ale Mixer", "Guava Nectar"},
                        DietaryType.VEGAN, 45, 12, 0.5, 28.0, 0.0, 118, "", "LIQUID"),
                new DeptSpec("Tea, Coffee & Health Drinks", "tea-coffee-and-health-drinks",
                        new String[]{"Leaf & Dust Tea", "Instant & Filter Coffee", "Protein & Sports", "Malt Drinks", "Green & Herbal Tea"},
                        new String[]{"Tata Tea", "Nescafé", "Bru", "Bournvita", "Lipton"},
                        new String[]{"Gold Assam Tea", "Classic Instant Coffee", "South Indian Filter Roast", "Whey Isolate Sachet", "Chocolate Malt Drink", "Honey Lemon Green Tea", "Chamomile Infusion", "Cold Brew Concentrate", "Masala Chai Premix", "Electrolyte Hydration"},
                        DietaryType.VEG, 135, 12, 18.0, 22.0, 2.0, 178, "", "WEIGHT"),
                new DeptSpec("Instant & Frozen Food", "instant-and-frozen-food",
                        new String[]{"Noodles & Pasta", "Ready to Eat", "Frozen Snacks", "Ice Cream & Kulfi", "Idli & Dosa Batters"},
                        new String[]{"Maggi", "ID Fresh", "MTR", "McCain", "Kwality Wall's"},
                        new String[]{"2-Minute Masala Noodles", "Fresh Idli Dosa Batter", "Dal Makhani Bowl", "Crispy French Fries", "Malai Kulfi Stick", "Penne Wheat Pasta", "Smiles Potato Bites", "Paneer Tikka Wrap", "Vanilla Bean Tub", "Rava Upma Cup"},
                        DietaryType.VEG, 78, 12, 9.0, 48.0, 8.0, 300, "GLUTEN", "PACK"),
                new DeptSpec("Bakery & Biscuits", "bakery-and-biscuits",
                        new String[]{"Cookies & Crackers", "Cream Biscuits", "Rusks & Khari", "Cakes & Muffins", "Artisan Croissants"},
                        new String[]{"Britannia", "Parle", "Sunfeast", "Unibic", "Theobroma"},
                        new String[]{"Good Day Cashew Cookies", "Bourbon Chocolate Cream", "Crispy Suji Rusk", "Choco Chip Muffin", "Butter Khari Puff", "Marie Gold Biscuits", "Oatmeal Digestive", "Dark Fantasy Choco", "Almond Biscotti", "Butter Croissant"},
                        DietaryType.VEG, 48, 18, 5.0, 52.0, 14.0, 355, "GLUTEN", "PACK"),
                new DeptSpec("Sweet Tooth & Chocolates", "sweet-tooth-and-chocolates",
                        new String[]{"Dark & Milk Chocolates", "Indian Sweets", "Dessert Spreads", "Candies & Mints", "Baking Mixes"},
                        new String[]{"Cadbury", "Amul", "Haldiram's", "Ferrero", "Hershey's"},
                        new String[]{"Dairy Milk Silk", "70% Dark Chocolate", "Kaju Katli Box", "Hazelnut Cocoa Spread", "Gulab Jamun Tin", "Mint Sugar-Free Drops", "Roasted Almond Bar", "Soan Papdi", "Brownie Baking Mix", "Caramel Fudge"},
                        DietaryType.VEG, 95, 18, 6.0, 46.0, 18.0, 370, "DAIRY", "PACK"),
                new DeptSpec("Sauces & Spreads", "sauces-and-spreads",
                        new String[]{"Tomato Ketchup", "Peanut Butter & Jams", "Pure Honey", "Asian Sauces", "Mayo & Dressings"},
                        new String[]{"Pintola", "Kissan", "Dabur", "Veeba", "FunFoods"},
                        new String[]{"Unsweetened Peanut Butter", "Fresh Tomato Ketchup", "Himalayan Wild Honey", "Schezwan Stir-Fry Sauce", "Veg Burger Mayonnaise", "Mixed Fruit Jam", "Dark Soy Sauce", "Chipotle Southwest Dressing", "Almond Butter", "Mint Chutney"},
                        DietaryType.VEGAN, 140, 12, 28.0, 16.0, 22.0, 374, "PEANUTS", "WEIGHT"),
                new DeptSpec("Chicken, Meat & Fish", "chicken-meat-and-fish",
                        new String[]{"Fresh Chicken", "Protein Eggs & Whites", "Mutton Cuts", "Fresh Seafood", "Ready-to-Cook Marinades"},
                        new String[]{"Licious", "Fresho", "Zorabian", "Godrej Real Good"},
                        new String[]{"Boneless Chicken Breast", "Chicken Curry Cut", "Pasteurized Egg Whites", "Rohu Bengali Cut", "Prawns Cleaned Deveined", "Mutton Boneless Cubes", "Peri-Peri Chicken Wings", "Seekh Kebab Pack", "Chicken Keema", "Smoked Salmon Fillet"},
                        DietaryType.NON_VEG, 240, 5, 62.0, 1.0, 8.0, 325, "", "WEIGHT"),
                new DeptSpec("Organic & Healthy Living", "organic-and-healthy-living",
                        new String[]{"High-Protein Foods", "Zero Sugar Choices", "Oats & Muesli", "Seeds & Superfoods", "Plant Milk"},
                        new String[]{"Quaker", "Yoga Bar", "True Elements", "So Good", "Pintola"},
                        new String[]{"High Protein Rolled Oats", "No-Added-Sugar Muesli", "Roasted Chia & Flax Seeds", "Unsweetened Almond Milk", "20g Protein Whey Bar", "Quinoa Organic Grain", "Pumpkin Seeds", "Soy Protein Isolate", "Stevia Natural Drops", "Cold-Pressed Olive Oil"},
                        DietaryType.VEGAN, 165, 5, 42.0, 34.0, 11.0, 405, "", "WEIGHT"),
                new DeptSpec("Personal Care & Grooming", "personal-care-and-grooming",
                        new String[]{"Face Care", "Hair Care", "Bath & Body", "Oral Care", "Deodorants & Grooming"},
                        new String[]{"Dove", "Nivea", "Minimalist", "Colgate", "Forest Essentials"},
                        new String[]{"Niacinamide Face Serum", "Deep Moisture Body Wash", "Intense Repair Shampoo", "Sensitive Herbal Toothpaste", "Roll-On Fresh Deodorant", "SPF 50 Matte Sunscreen", "Hydrating Face Cleanser", "Argan Hair Serum", "Charcoal Beard Wash", "Shea Body Lotion"},
                        DietaryType.NA, 195, 18, 0.0, 0.0, 0.0, 0, "", "LIQUID"),
                new DeptSpec("Cleaning Essentials", "cleaning-essentials",
                        new String[]{"Laundry Detergents", "Dishwash Gels", "Floor Cleaners", "Disinfectants", "Tissues & Foils"},
                        new String[]{"Surf Excel", "Vim", "Dettol", "Lizol", "Origami"},
                        new String[]{"Matic Liquid Detergent", "Lemon Dishwash Gel", "Citrus Floor Disinfectant", "Antiseptic Hygiene Liquid", "3-Ply Facial Tissues", "Heavy Duty Kitchen Foil", "Fabric Conditioner", "Glass Surface Spray", "Compostable Trash Bags", "Microfiber Scrub Pads"},
                        DietaryType.NA, 155, 18, 0.0, 0.0, 0.0, 0, "", "LIQUID"),
                new DeptSpec("Home & Office", "home-and-office",
                        new String[]{"Batteries & Power", "LED Bulbs", "Kitchen Tools", "Stationery", "Party Supplies"},
                        new String[]{"Duracell", "Philips", "Cello", "Classmate", "Flyck Basics"},
                        new String[]{"AA Alkaline Batteries", "9W Cool White LED Bulb", "Borosilicate Lunch Box", "Unruled Spiral Notebook", "Gel Ballpoint Pens", "USB-C Fast Braided Cable", "Paper Party Cups", "Stainless Steel Whisk", "Sticky Notes Cube", "Surge Power Strip"},
                        DietaryType.NA, 160, 18, 0.0, 0.0, 0.0, 0, "", "PACK"),
                new DeptSpec("Baby Care", "baby-care",
                        new String[]{"Diapers & Pants", "Baby Wipes", "Baby Cereal & Food", "Bath & Skin", "Feeding Bottles"},
                        new String[]{"Pampers", "Huggies", "Cetaphil Baby", "Nestlé Cerelac", "Sebamed"},
                        new String[]{"Soft Pants Diapers", "99% Water Baby Wipes", "Wheat Apple Infant Cereal", "Tear-Free Baby Wash", "Daily Moisturizing Baby Lotion", "Diaper Rash Cream", "BPA-Free Sippy Bottle", "Organic Oat Puffs", "Gentle Baby Powder", "Baby Laundry Liquid"},
                        DietaryType.NA, 225, 12, 6.0, 28.0, 4.0, 172, "", "PACK"),
                new DeptSpec("Pharma & Wellness", "pharma-and-wellness",
                        new String[]{"OTC Essentials", "Electrolytes & ORS", "Vitamins & Immunity", "First Aid", "Hygiene & Masks"},
                        new String[]{"Dettol", "Electral", "Dabur", "Cipla", "Fast&Up"},
                        new String[]{"ORS Hydration Sachet", "Vitamin C + Zinc Effervescent", "Waterproof Adhesive Bandages", "Digital Thermometer", "Herbal Cough Syrup", "Pain Relief Gel", "Hand Sanitizer Pocket", "Crepe Compression Bandage", "Melatonin Sleep Gummies", "Antacid Mint Suspension"},
                        DietaryType.VEG, 92, 12, 0.0, 8.0, 0.0, 32, "", "PACK"),
                new DeptSpec("Pet Care", "pet-care",
                        new String[]{"Dog Food", "Cat Food", "Pet Treats", "Grooming & Shampoo", "Litter & Accessories"},
                        new String[]{"Pedigree", "Whiskas", "Drools", "Royal Canin"},
                        new String[]{"Adult Chicken Dog Kibble", "Ocean Fish Cat Gravy", "Calcium Milk Bone Treats", "Oatmeal Anti-Itch Shampoo", "Clumping Bentonite Litter", "Puppy Starter Grain-Free", "Tuna Salmon Cat Treats", "Dental Chew Sticks", "Pet Paw Balm", "Stainless Feeding Bowl"},
                        DietaryType.NON_VEG, 185, 18, 28.0, 32.0, 12.0, 348, "", "WEIGHT"),
                new DeptSpec("Pooja, Festive & Essentials", "pooja-festive-and-essentials",
                        new String[]{"Agarbatti & Dhoop", "Diyas & Wicks", "Camphor & Samagri", "Festive Gift Packs", "Everyday Utilities"},
                        new String[]{"Mangaldeep", "Cycle Pure", "Patanjali", "Phool"},
                        new String[]{"Sandalwood Incense Sticks", "Pure Bhimseni Camphor", "Terracotta Clay Diyas", "Cotton Pooja Wicks", "Ghee Diya Battis", "Rosewater Spray", "Havan Samagri Mix", "Copper Kalash Vessel", "Festive Dry Fruit Box", "Matchbox Safety Pack"},
                        DietaryType.NA, 65, 5, 0.0, 0.0, 0.0, 0, "", "PACK")
        );
    }
}

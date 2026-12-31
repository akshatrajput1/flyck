package com.flyck.common.config;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import com.flyck.ai.service.PgVectorSearchService;
import com.flyck.auth.entity.PickerProfile;
import com.flyck.auth.entity.RiderProfile;
import com.flyck.auth.entity.User;
import com.flyck.auth.entity.User.Role;
import com.flyck.auth.repository.PickerProfileRepository;
import com.flyck.auth.repository.RiderProfileRepository;
import com.flyck.auth.repository.UserRepository;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.entity.Product.DietaryType;
import com.flyck.inventory.dto.AddStockRequest;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.promo.entity.Coupon;
import com.flyck.promo.entity.Coupon.DiscountType;
import com.flyck.promo.repository.CouponRepository;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;
import com.flyck.store.service.GeofencingService;
import com.flyck.store.service.StoreCatalogService;

import lombok.RequiredArgsConstructor;

@Component
@Order(1)
@RequiredArgsConstructor
public class DataSeeder implements CommandLineRunner {

    private final DarkStoreRepository storeRepo;
    private final StoreCatalogService catalogService;
    private final GeofencingService geofencingService;
    private final PgVectorSearchService vectorSearchService;
    private final InventoryService inventoryService;
    private final StoreInventoryRepository inventoryRepo;
    private final InventoryBatchRepository batchRepo;
    private final UserRepository userRepo;
    private final PickerProfileRepository pickerRepo;
    private final RiderProfileRepository riderRepo;
    private final CouponRepository couponRepo;
    private final PasswordEncoder passwordEncoder;

    @Value("${flyck.demo-mode:false}")
    private boolean demoMode;
    @Value("${flyck.demo.password:}")
    private String demoPassword;
    @Value("${flyck.admin.email:}")
    private String adminEmail;
    @Value("${flyck.admin.password:}")
    private String adminPassword;
    @Value("${flyck.seed.catalog:true}")
    private boolean seedCatalog;

    @Override
    public void run(String... args) {
        DarkStore store1 = storeRepo.findAll().stream().findFirst().orElseGet(()
                -> storeRepo.save(DarkStore.builder()
                        .name("Flyck Hub Sector-6")
                        .area("Sector 6, Bhilai")
                        .latitude(21.201)
                        .longitude(81.355)
                        .serviceRadiusKm(6.0)
                        .servicePolygonWkt(DarkStore.buildPolygonWkt(21.201, 81.355, 6.0))
                        .active(true)
                        .open(true)
                        .surgeFee(BigDecimal.ZERO)
                        .build())
        );
        geofencingService.syncStorePolygon(store1);

        if (demoMode) {
            seedUser("Akshat Singh Rajput", "akshat@flyck.dev", "9000000001", Role.CUSTOMER, null, null);
            seedUser("Rohan Picker", "picker1@flyck.dev", "9000000002", Role.PICKER, store1.getId(), null);
            seedUser("Vikram Rider", "rider1@flyck.dev", "9000000003", Role.RIDER, null, "CG-07-FL-1024");
            seedUser("Flyck Ops Admin", "admin@flyck.dev", "9000000004", Role.ADMIN, null, null);
        }
        if (!adminEmail.isBlank() && !adminPassword.isBlank() && userRepo.findByEmail(adminEmail).isEmpty()) {
            userRepo.save(User.builder().name("Admin").email(adminEmail).phone("0000000000")
                    .passwordHash(passwordEncoder.encode(adminPassword)).role(Role.ADMIN).active(true).build());
        }

        record SeedSku(String sku, String name, String brand, String category, String unit,
                String mrp, String price, String bin, boolean bestseller,
                DietaryType diet, double proteinG, int calories, String allergens,
                boolean sponsored, String sponsorTag, String desc) {}

        if (!seedCatalog) {
            return;
        }

        List<SeedSku> items = List.of(
                new SeedSku("MLK-AMUL-500", "Amul Taaza Toned Milk", "Amul", "Dairy & Bread", "500 ml", "29", "27", "A1-01", true,
                        DietaryType.VEG, 15.0, 290, "DAIRY", false, null, "Pasteurized toned milk rich in calcium and protein"),
                new SeedSku("MLK-MOTHER-500", "Mother Dairy Full Cream Milk", "Mother Dairy", "Dairy & Bread", "500 ml", "34", "33", "A1-02", false,
                        DietaryType.VEG, 16.0, 420, "DAIRY", true, "Sponsored", "Creamy full cream milk ideal for tea, coffee, and smoothies"),
                new SeedSku("PNR-AMUL-200", "Amul Malai Fresh Paneer", "Amul", "Dairy & Bread", "200 g", "98", "89", "A1-05", true,
                        DietaryType.VEG, 38.0, 540, "DAIRY", false, null, "High-protein fresh cottage cheese block for curries and meal prep"),
                new SeedSku("CURD-EPIG-400", "Epigamia High Protein Greek Yogurt", "Epigamia", "Dairy & Bread", "400 g", "145", "129", "A1-06", true,
                        DietaryType.VEG, 36.0, 310, "DAIRY", true, "Sponsored", "Thick strained Greek yogurt packed with natural dairy protein"),
                new SeedSku("BRD-BRIT-400", "Britannia Whole Wheat Bread", "Britannia", "Dairy & Bread", "400 g", "55", "50", "A2-04", true,
                        DietaryType.VEG, 32.0, 980, "GLUTEN", false, null, "100% whole wheat brown bread loaves"),
                new SeedSku("EGG-FARM-6", "Farm Fresh White Eggs", "Eggoz", "Dairy & Bread", "6 pcs", "65", "54", "A3-01", true,
                        DietaryType.EGG, 39.0, 430, "EGGS", false, null, "UV-sanitized nutritionist-fed farm fresh eggs"),
                new SeedSku("PNT-PINT-350", "Pintola High Protein Peanut Butter", "Pintola", "Breakfast & Fitness", "350 g", "210", "179", "B2-01", true,
                        DietaryType.VEG, 105.0, 2100, "PEANUTS", true, "Sponsored", "Unsweetened dark roasted 30g/100g high protein peanut butter"),
                new SeedSku("OAT-QUAK-500", "Quaker Rolled Oats", "Quaker", "Breakfast & Fitness", "500 g", "110", "95", "B2-02", false,
                        DietaryType.VEG, 62.0, 1900, "GLUTEN", false, null, "100% wholegrain rolled oats for high-protein breakfast bowls"),
                new SeedSku("SNK-LAYS-50", "Lay's India's Magic Masala", "Lay's", "Snacks & Munchies", "50 g", "20", "20", "B1-02", true,
                        DietaryType.VEG, 3.0, 265, "", false, null, "Crispy spiced potato chips"),
                new SeedSku("SNK-KURK-75", "Kurkure Masala Munch", "Kurkure", "Snacks & Munchies", "75 g", "20", "18", "B1-03", false,
                        DietaryType.VEG, 4.5, 390, "", false, null, "Crunchy masala corn puffs"),
                new SeedSku("BEV-COKE-750", "Coca-Cola Soft Drink", "Coca-Cola", "Cold Drinks", "750 ml", "45", "40", "C2-01", true,
                        DietaryType.VEG, 0.0, 315, "", false, null, "Chilled sparkling cola bottle"),
                new SeedSku("VEG-TOM-500", "Hybrid Red Tomatoes", "Flyck Fresh", "Fruits & Veggies", "500 g", "32", "24", "D1-05", false,
                        DietaryType.VEG, 4.5, 90, "", false, null, "Juicy farm-picked red tomatoes"),
                new SeedSku("STP-TATA-1KG", "Tata Salt Iodized", "Tata", "Pantry Staples", "1 kg", "28", "26", "E1-01", false,
                        DietaryType.VEG, 0.0, 0, "", false, null, "Vacuum evaporated iodized cooking salt"),
                new SeedSku("STP-FORT-1L", "Fortune Sunlite Sunflower Oil", "Fortune", "Pantry Staples", "1 L", "155", "139", "E1-02", false,
                        DietaryType.VEG, 0.0, 8840, "", false, null, "Light refined cooking oil")
        );

        for (SeedSku s : items) {
            catalogService.createOrUpdateProduct(Product.builder()
                    .sku(s.sku())
                    .name(s.name())
                    .brand(s.brand())
                    .description(s.desc())
                    .category(s.category())
                    .unit(s.unit())
                    .mrp(new BigDecimal(s.mrp()))
                    .sellingPrice(new BigDecimal(s.price()))
                    .gstRate(new BigDecimal("5.00"))
                    .dietaryType(s.diet())
                    .proteinGrams(s.proteinG())
                    .calories(s.calories())
                    .allergens(s.allergens())
                    .isSponsored(s.sponsored())
                    .sponsorTag(s.sponsorTag())
                    .bestseller(s.bestseller())
                    .build());

            if (inventoryRepo.findByStoreIdAndSku(store1.getId(), s.sku()).isEmpty()) {
                inventoryService.addOrRestockItem(new AddStockRequest(
                        store1.getId(), s.sku(), s.name(), 25, 5, 20
                ));
            }
            inventoryRepo.findByStoreIdAndSku(store1.getId(), s.sku()).ifPresent(inv -> {
                if (inv.getBinLocation() == null || inv.getBinLocation().isBlank()) {
                    inv.setBinLocation(s.bin());
                    inventoryRepo.save(inv);
                }
            });

            seedFreshnessBatches(store1.getId(), s.sku());
        }

        vectorSearchService.syncAllProductEmbeddings();

        if (couponRepo.findByCodeIgnoreCaseAndActiveTrue("WELCOME50").isEmpty()) {
            couponRepo.save(Coupon.builder()
                    .code("WELCOME50")
                    .title("Flat ₹50 off on orders above ₹199")
                    .discountType(DiscountType.FLAT)
                    .discountValue(new BigDecimal("50.00"))
                    .minOrderAmount(new BigDecimal("199.00"))
                    .active(true)
                    .expiresAt(LocalDateTime.now().plusMonths(6))
                    .build());
        }
    }

    private void seedFreshnessBatches(Long storeId, String sku) {
        List<InventoryBatch> existing = batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(storeId, sku);
        if (existing.size() >= 2) {
            return;
        }
        String shortSku = sku.length() > 6 ? sku.substring(0, 6) : sku;
        if (existing.isEmpty()) {
            batchRepo.save(InventoryBatch.builder()
                    .storeId(storeId)
                    .sku(sku)
                    .batchCode("B-" + shortSku + "-TODAY")
                    .expiryDate(LocalDate.now().plusDays(1))
                    .ripenessTag("Eat today")
                    .availableQuantity(10)
                    .reservedQuantity(0)
                    .build());
        }
        batchRepo.save(InventoryBatch.builder()
                .storeId(storeId)
                .sku(sku)
                .batchCode("B-" + shortSku + "-3D")
                .expiryDate(LocalDate.now().plusDays(3))
                .ripenessTag("Eat in 3 days")
                .availableQuantity(15)
                .reservedQuantity(0)
                .build());
    }

    private void seedUser(String name, String email, String phone, Role role, Long storeId, String vehicle) {
        if (userRepo.findByEmail(email).isPresent()) {
            return;
        }
        String rawPass = (demoPassword != null && !demoPassword.isBlank()) ? demoPassword : "Password@123";
        User user = userRepo.save(User.builder()
                .name(name)
                .email(email)
                .phone(phone)
                .passwordHash(passwordEncoder.encode(rawPass))
                .role(role)
                .active(true)
                .build());

        if (role == Role.PICKER && storeId != null) {
            pickerRepo.save(PickerProfile.builder()
                    .userId(user.getId())
                    .assignedStoreId(storeId)
                    .onShift(true)
                    .build());
        } else if (role == Role.RIDER && vehicle != null) {
            riderRepo.save(RiderProfile.builder()
                    .userId(user.getId())
                    .vehicleNumber(vehicle)
                    .online(true)
                    .busy(false)
                    .build());
        }
    }
}

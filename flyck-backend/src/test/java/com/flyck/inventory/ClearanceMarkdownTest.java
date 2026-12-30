package com.flyck.inventory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.cart.service.PricingService;
import com.flyck.catalog.entity.Product;
import com.flyck.inventory.dto.ReplenishmentDtos.ExpiringBatchDto;
import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.InventoryLedger;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.InventoryLedgerRepository;
import com.flyck.inventory.repository.PurchaseOrderRepository;
import com.flyck.inventory.repository.RestockSubscriptionRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.repository.SupplierProductRepository;
import com.flyck.inventory.repository.SupplierRepository;
import com.flyck.inventory.service.ReplenishmentService;

class ClearanceMarkdownTest {

    private static final class Mocks {
        final PurchaseOrderRepository poRepo = Mockito.mock(PurchaseOrderRepository.class);
        final StoreInventoryRepository invRepo = Mockito.mock(StoreInventoryRepository.class);
        final InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        final InventoryLedgerRepository ledgerRepo = Mockito.mock(InventoryLedgerRepository.class);
        final SupplierRepository supRepo = Mockito.mock(SupplierRepository.class);
        final SupplierProductRepository spRepo = Mockito.mock(SupplierProductRepository.class);
        final RestockSubscriptionRepository subRepo = Mockito.mock(RestockSubscriptionRepository.class);
        final StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        final SimpMessagingTemplate ws = Mockito.mock(SimpMessagingTemplate.class);
        final JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);
        final ReplenishmentService service = new ReplenishmentService(
                poRepo, invRepo, batchRepo, ledgerRepo, supRepo, spRepo, subRepo, redis, ws, jdbc);
    }

    @Test
    void clearancePricingIsBoundedBetween5And50Percent() {
        BigDecimal base = new BigDecimal("100.00");

        assertThat(InventoryBatch.applyClearance(base, null)).isEqualByComparingTo("100.00");
        assertThat(InventoryBatch.applyClearance(base, 4)).isEqualByComparingTo("100.00");
        assertThat(InventoryBatch.applyClearance(base, 51)).isEqualByComparingTo("100.00");
        assertThat(InventoryBatch.applyClearance(base, 10)).isEqualByComparingTo("90.00");
        assertThat(InventoryBatch.applyClearance(base, 50)).isEqualByComparingTo("50.00");
        assertThat(InventoryBatch.applyClearance(new BigDecimal("99.99"), 15))
                .isEqualByComparingTo("84.99");

        InventoryBatch batch = InventoryBatch.builder().clearanceDiscountPct(4).build();
        assertThat(batch.hasClearance()).isFalse();
        assertThat(batch.effectiveClearancePct()).isNull();
        batch.setClearanceDiscountPct(20);
        assertThat(batch.hasClearance()).isTrue();
        assertThat(batch.clearancePrice(base)).isEqualByComparingTo("80.00");
    }

    @Test
    void expiringSoonWindowIsStrictlyTomorrowThroughDayAfterAndExcludesExpired() {
        Mocks m = new Mocks();
        LocalDate today = LocalDate.now();
        Mockito.when(m.batchRepo
                .findByExpiryDateBetweenAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
                        Mockito.any(), Mockito.any(), Mockito.anyInt()))
                .thenReturn(List.of());

        List<ExpiringBatchDto> result = m.service.listExpiringSoonBatches(1L);

        assertThat(result).isEmpty();
        Mockito.verify(m.batchRepo)
                .findByExpiryDateBetweenAndAvailableQuantityGreaterThanOrderByExpiryDateAsc(
                        today.plusDays(1), today.plusDays(2), 0);
    }

    @Test
    void clearanceRejectsOutOfRangePercentExpiredDistantAndEmptyBatches() {
        Mocks m = new Mocks();
        LocalDate today = LocalDate.now();

        assertThatThrownBy(() -> m.service.applyClearanceMarkdown(1L, 4))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> m.service.applyClearanceMarkdown(1L, 51))
                .isInstanceOf(IllegalArgumentException.class);
        Mockito.verify(m.batchRepo, Mockito.never()).lockById(Mockito.anyLong());

        InventoryBatch expired = InventoryBatch.builder()
                .id(2L).storeId(1L).sku("SKU-EXP").availableQuantity(5)
                .expiryDate(today.minusDays(1)).build();
        Mockito.when(m.batchRepo.lockById(2L)).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> m.service.applyClearanceMarkdown(2L, 20))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Expired");

        InventoryBatch distant = InventoryBatch.builder()
                .id(3L).storeId(1L).sku("SKU-FAR").availableQuantity(5)
                .expiryDate(today.plusDays(3)).build();
        Mockito.when(m.batchRepo.lockById(3L)).thenReturn(Optional.of(distant));
        assertThatThrownBy(() -> m.service.applyClearanceMarkdown(3L, 20))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("48 hours");

        InventoryBatch empty = InventoryBatch.builder()
                .id(4L).storeId(1L).sku("SKU-EMPTY").availableQuantity(0)
                .expiryDate(today.plusDays(1)).build();
        Mockito.when(m.batchRepo.lockById(4L)).thenReturn(Optional.of(empty));
        assertThatThrownBy(() -> m.service.applyClearanceMarkdown(4L, 20))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no available stock");
    }

    @Test
    void applyingClearancePersistsPctAndReturnsDiscountedDto() {
        Mocks m = new Mocks();
        LocalDate today = LocalDate.now();
        InventoryBatch batch = InventoryBatch.builder()
                .id(5L).storeId(1L).sku("SKU-TOM").batchCode("B-TOM-1")
                .availableQuantity(8).expiryDate(today.plusDays(1))
                .unitCost(new BigDecimal("20.00")).build();
        Mockito.when(m.batchRepo.lockById(5L)).thenReturn(Optional.of(batch));
        Mockito.when(m.batchRepo.save(Mockito.any(InventoryBatch.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> meta = new HashMap<>();
        meta.put("store_product_name", "Baby Potatoes");
        meta.put("catalog_product_name", "Baby Potatoes 500 g");
        meta.put("selling_price", new BigDecimal("40.00"));
        Mockito.when(m.jdbc.queryForList(Mockito.anyString(), Mockito.any(Object[].class)))
                .thenReturn(List.of(meta));
        Mockito.when(m.invRepo.findByStoreIdAndSku(1L, "SKU-TOM")).thenReturn(Optional.empty());

        ExpiringBatchDto dto = m.service.applyClearanceMarkdown(5L, 25);

        assertThat(batch.getClearanceDiscountPct()).isEqualTo(25);
        assertThat(dto.batchId()).isEqualTo(5L);
        assertThat(dto.productName()).isEqualTo("Baby Potatoes");
        assertThat(dto.clearanceDiscountPct()).isEqualTo(25);
        assertThat(dto.clearancePrice()).isEqualByComparingTo("30.00");
        assertThat(dto.daysToExpiry()).isEqualTo(1L);
        assertThat(dto.freshnessLabel()).isEqualTo("Expiring tomorrow");
    }

    @Test
    void fefoPricingSkipsExpiredBatchAndAppliesClearanceOnEarliestActiveBatch() {
        InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        PricingService pricing = new PricingService(null, null, null);
        ReflectionTestUtils.setField(pricing, "batchRepo", batchRepo);

        LocalDate today = LocalDate.now();
        InventoryBatch expired = InventoryBatch.builder()
                .id(10L).storeId(1L).sku("SKU-TOM").availableQuantity(5)
                .expiryDate(today.minusDays(1)).clearanceDiscountPct(50).build();
        InventoryBatch active = InventoryBatch.builder()
                .id(11L).storeId(1L).sku("SKU-TOM").availableQuantity(5)
                .expiryDate(today.plusDays(1)).clearanceDiscountPct(25).build();
        Mockito.when(batchRepo.findByStoreIdAndSkuOrderByExpiryDateAsc(1L, "SKU-TOM"))
                .thenReturn(List.of(expired, active));

        Product product = Product.builder().sku("SKU-TOM").sellingPrice(new BigDecimal("40.00")).build();

        BigDecimal price = pricing.effectiveUnitPrice(product, 1L, "SKU-TOM", null);
        assertThat(price).isEqualByComparingTo("30.00");

        // Explicitly selecting an expired/quarantined batch never applies clearance.
        Mockito.when(batchRepo.findById(10L)).thenReturn(Optional.of(expired));
        BigDecimal explicitExpired = pricing.effectiveUnitPrice(product, 1L, "SKU-TOM", 10L);
        assertThat(explicitExpired).isEqualByComparingTo("40.00");
    }
}

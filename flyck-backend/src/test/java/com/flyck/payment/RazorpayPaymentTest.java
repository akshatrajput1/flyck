package com.flyck.payment;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.ArgumentMatchers.any;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.inventory.entity.InventoryBatch;
import com.flyck.inventory.entity.InventoryLedger;
import com.flyck.inventory.entity.InventoryLedger.MovementType;
import com.flyck.inventory.entity.InventoryReservation;
import com.flyck.inventory.entity.InventoryReservation.ReservationStatus;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.entity.StoreInventory.RestockStatus;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.inventory.repository.InventoryLedgerRepository;
import com.flyck.inventory.repository.InventoryReservationRepository;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.service.InventoryService;
import com.flyck.inventory.service.ReplenishmentService;
import com.flyck.order.repository.OrderRepository;
import com.flyck.payment.repository.PaymentRefundRepository;
import com.flyck.payment.repository.PaymentTransactionRepository;
import com.flyck.payment.service.PaymentService;
import com.flyck.payment.service.RazorpayConfig;
import com.flyck.payment.service.RazorpayGatewayClient;
import com.flyck.realtime.service.OrderEventPublisher;

class RazorpayPaymentTest {

    @Test
    void rawBodyWebhookHmacVerifiesExactBytesAndRejectsMismatch() {
        String secret = "whsec_test_1234567890";
        byte[] raw = "{\"event\":\"payment.captured\",\"payload\":{}}".getBytes(StandardCharsets.UTF_8);
        String validSig = RazorpayGatewayClient.computeHmacSha256Hex(secret, raw);

        assertTrue(RazorpayGatewayClient.verifyWebhookSignature(raw, validSig, secret));
        assertFalse(RazorpayGatewayClient.verifyWebhookSignature(raw, validSig.replace('a', 'b'), secret));

        byte[] mutated = "{\"event\":\"payment.captured\", \"payload\":{}}".getBytes(StandardCharsets.UTF_8);
        assertFalse(RazorpayGatewayClient.verifyWebhookSignature(mutated, validSig, secret));
    }

    @Test
    void checkoutCallbackSignatureVerifiesAndRejectsTampering() {
        String keySecret = "rzp_secret_unit_test";
        String orderId = "order_TestABC123";
        String paymentId = "pay_TestXYZ789";
        String sig = RazorpayGatewayClient.computeHmacSha256Hex(
                keySecret, (orderId + "|" + paymentId).getBytes(StandardCharsets.UTF_8));

        assertTrue(RazorpayGatewayClient.verifyCheckoutSignature(orderId, paymentId, sig, keySecret));
        assertFalse(RazorpayGatewayClient.verifyCheckoutSignature(orderId, "pay_TAMPERED", sig, keySecret));
        assertFalse(RazorpayGatewayClient.verifyCheckoutSignature(orderId, paymentId, "deadbeef", keySecret));
    }

    @Test
    void webhookEventIdDeduplicationSkipsSecondDelivery() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("dev");
        RazorpayConfig cfg = new RazorpayConfig(env);
        ReflectionTestUtils.setField(cfg, "provider", "razorpay");
        ReflectionTestUtils.setField(cfg, "keyId", "rzp_test_abc");
        ReflectionTestUtils.setField(cfg, "keySecret", "secret_abc");
        ReflectionTestUtils.setField(cfg, "webhookSecret", "whsec_abc");

        RazorpayGatewayClient client = new RazorpayGatewayClient(cfg);
        PaymentTransactionRepository txnRepo = Mockito.mock(PaymentTransactionRepository.class);
        PaymentRefundRepository refundRepo = Mockito.mock(PaymentRefundRepository.class);
        OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        InventoryService invSvc = Mockito.mock(InventoryService.class);
        OrderEventPublisher pub = Mockito.mock(OrderEventPublisher.class);
        JdbcTemplate jdbc = Mockito.mock(JdbcTemplate.class);

        PaymentService svc = new PaymentService(cfg, client, txnRepo, refundRepo, orderRepo, invSvc, pub, jdbc);

        byte[] raw = "{\"event\":\"payment.failed\",\"payload\":{}}".getBytes(StandardCharsets.UTF_8);
        String sig = RazorpayGatewayClient.computeHmacSha256Hex("whsec_abc", raw);

        // First delivery inserts row (1), second delivery is conflict-ignored (0)
        Mockito.when(jdbc.update(any(String.class), any(), any(), any())).thenReturn(1, 0);

        var first = svc.handleRawWebhook("evt_123", sig, raw);
        var second = svc.handleRawWebhook("evt_123", sig, raw);
        var badSig = svc.handleRawWebhook("evt_124", "invalid_sig", raw);

        assertEquals(200, first.statusCode());
        assertEquals("OK", first.status());
        assertEquals(200, second.statusCode());
        assertEquals("DUPLICATE", second.status());
        assertEquals(401, badSig.statusCode());
    }

    @Test
    void razorpayConfigFailsFastInProdWithoutKeysButAllowsDev() {
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        RazorpayConfig prodCfg = new RazorpayConfig(prod);
        ReflectionTestUtils.setField(prodCfg, "provider", "razorpay");
        ReflectionTestUtils.setField(prodCfg, "keyId", "");
        ReflectionTestUtils.setField(prodCfg, "keySecret", "");
        ReflectionTestUtils.setField(prodCfg, "webhookSecret", "");
        assertThrows(IllegalStateException.class, () -> ReflectionTestUtils.invokeMethod(prodCfg, "validateConfig"));

        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");
        RazorpayConfig devCfg = new RazorpayConfig(dev);
        ReflectionTestUtils.setField(devCfg, "provider", "razorpay");
        ReflectionTestUtils.setField(devCfg, "keyId", "");
        ReflectionTestUtils.setField(devCfg, "keySecret", "");
        ReflectionTestUtils.setField(devCfg, "webhookSecret", "");
        assertDoesNotThrow(() -> ReflectionTestUtils.invokeMethod(devCfg, "validateConfig"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void cancelledConfirmedOrderRestoresStoreAndBatchStockWithCompensatingLedger() {
        StoreInventoryRepository invRepo = Mockito.mock(StoreInventoryRepository.class);
        InventoryReservationRepository resRepo = Mockito.mock(InventoryReservationRepository.class);
        InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        InventoryLedgerRepository ledgerRepo = Mockito.mock(InventoryLedgerRepository.class);
        ReplenishmentService replenishmentService = Mockito.mock(ReplenishmentService.class);
        StringRedisTemplate redis = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = Mockito.mock(ValueOperations.class);
        Mockito.when(redis.opsForValue()).thenReturn(valueOps);

        InventoryService svc = new InventoryService(
                invRepo, resRepo, batchRepo, ledgerRepo, replenishmentService, redis);

        InventoryReservation res = InventoryReservation.builder()
                .orderReference("ORD-CANCEL1")
                .storeId(1L).sku("SKU-A").quantity(3).batchId(44L)
                .status(ReservationStatus.CONFIRMED)
                .build();
        StoreInventory inv = StoreInventory.builder()
                .storeId(1L).sku("SKU-A").productName("Milk")
                .availableStock(5).reservedStock(0).damagedStock(0)
                .reorderLevel(2).reorderQuantity(10).restockStatus(RestockStatus.IDLE)
                .build();
        InventoryBatch batch = InventoryBatch.builder()
                .id(44L).storeId(1L).sku("SKU-A").batchCode("B-44")
                .expiryDate(LocalDate.now().plusDays(5)).ripenessTag("Fresh")
                .availableQuantity(5).reservedQuantity(0).unitCost(BigDecimal.TEN)
                .build();

        Mockito.when(resRepo.findByOrderReference("ORD-CANCEL1")).thenReturn(List.of(res));
        Mockito.when(invRepo.findByStoreIdAndSkuWithLock(1L, "SKU-A")).thenReturn(Optional.of(inv));
        Mockito.when(batchRepo.lockById(44L)).thenReturn(Optional.of(batch));

        svc.restockCancelledConfirmedOrder("ORD-CANCEL1", "Cancelled by customer");

        assertEquals(8, inv.getAvailableStock());
        assertEquals(8, batch.getAvailableQuantity());
        assertEquals(ReservationStatus.CANCELLED, res.getStatus());
        Mockito.verify(ledgerRepo).save(Mockito.argThat((InventoryLedger l) ->
                l.getMovementType() == MovementType.ORDER_CANCELLED_RESTOCK
                        && l.getQuantityChange() == 3
                        && l.getBalanceAfter() == 8));
        Mockito.verify(valueOps).set(Mockito.eq("stock:1:SKU-A"), Mockito.eq("8"), any(java.time.Duration.class));
    }
}

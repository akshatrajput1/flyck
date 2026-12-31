package com.flyck;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.flyck.inventory.dto.AddStockRequest;
import com.flyck.inventory.dto.ReserveRequest;
import com.flyck.inventory.entity.StoreInventory;
import com.flyck.inventory.repository.StoreInventoryRepository;
import com.flyck.inventory.service.InventoryService;

@SpringBootTest
class FlyckBackendApplicationTests {

    @DynamicPropertySource
    static void registerEphemeralSecrets(DynamicPropertyRegistry registry) {
        SecureRandom rng = new SecureRandom();
        byte[] jwtKey = new byte[32];
        byte[] webhookKey = new byte[32];
        byte[] mediaKey = new byte[32];
        rng.nextBytes(jwtKey);
        rng.nextBytes(webhookKey);
        rng.nextBytes(mediaKey);
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(jwtKey));
        registry.add("flyck.payment.webhook-secret", () -> Base64.getEncoder().encodeToString(webhookKey));
        registry.add("flyck.storage.local-signing-secret", () -> Base64.getEncoder().encodeToString(mediaKey));
    }

    @Autowired
    private InventoryService inventoryService;

    @Autowired
    private StoreInventoryRepository inventoryRepo;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void contextLoads() {
    }

    @Test
    void hikariConnectionInitSqlSetsPostgresLockTimeoutSafetyNet() {
        String lockTimeout = jdbcTemplate.queryForObject("SHOW lock_timeout", String.class);
        assertThat(lockTimeout).isEqualTo("5s");
    }

    @Test
    void reportDamagedStockDefersReorderUntilAfterCommitWithoutSelfDeadlock() {
        Long testStoreId = 9902L;
        String testSku = "DMG-TEST-" + UUID.randomUUID().toString().substring(0, 6);
        try {
            inventoryService.addOrRestockItem(new AddStockRequest(testStoreId, testSku, "Damage Test Milk", 5, 10, 12));

            long start = System.nanoTime();
            inventoryService.reportDamagedStock(testStoreId, testSku, 2, "integration test");
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            // A self-deadlock would block on the 5s PostgreSQL lock_timeout instead of completing promptly.
            assertThat(elapsedMs).isLessThan(4_000L);
            StoreInventory after = inventoryRepo.findByStoreIdAndSku(testStoreId, testSku).orElseThrow();
            assertThat(after.getAvailableStock()).isEqualTo(3);
            assertThat(after.getRestockStatus()).isEqualTo(StoreInventory.RestockStatus.PO_GENERATED);
            Integer poCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM purchase_orders WHERE store_id = ? AND sku = ? AND trigger_reason = 'DAMAGE_WRITEOFF'",
                    Integer.class, testStoreId, testSku);
            assertThat(poCount).isEqualTo(1);
        } finally {
            cleanupInventory(testStoreId, testSku);
        }
    }

    @Test
    void quarantineExpiredBatchesDefersReorderUntilAfterCommitWithoutSelfDeadlock() {
        Long testStoreId = 9903L;
        String testSku = "EXP-TEST-" + UUID.randomUUID().toString().substring(0, 6);
        try {
            inventoryService.addOrRestockItem(new AddStockRequest(testStoreId, testSku, "Expiry Test Milk", 4, 10, 12));
            jdbcTemplate.update(
                    "UPDATE inventory_batches SET expiry_date = CURRENT_DATE - 1 WHERE store_id = ? AND sku = ?",
                    testStoreId, testSku);

            long start = System.nanoTime();
            inventoryService.quarantineExpiredBatches();
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

            // A self-deadlock would block on the 5s PostgreSQL lock_timeout instead of completing promptly.
            assertThat(elapsedMs).isLessThan(4_000L);
            StoreInventory after = inventoryRepo.findByStoreIdAndSku(testStoreId, testSku).orElseThrow();
            assertThat(after.getAvailableStock()).isZero();
            assertThat(after.getRestockStatus()).isEqualTo(StoreInventory.RestockStatus.PO_GENERATED);
            Integer poCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM purchase_orders WHERE store_id = ? AND sku = ? AND trigger_reason = 'EXPIRY_QUARANTINE'",
                    Integer.class, testStoreId, testSku);
            assertThat(poCount).isEqualTo(1);
        } finally {
            cleanupInventory(testStoreId, testSku);
        }
    }

    private void cleanupInventory(Long storeId, String sku) {
        jdbcTemplate.update("DELETE FROM purchase_orders WHERE store_id = ? AND sku = ?", storeId, sku);
        jdbcTemplate.update("DELETE FROM inventory_reservations WHERE store_id = ? AND sku = ?", storeId, sku);
        jdbcTemplate.update("DELETE FROM inventory_ledger WHERE store_id = ? AND sku = ?", storeId, sku);
        jdbcTemplate.update("DELETE FROM inventory_batches WHERE store_id = ? AND sku = ?", storeId, sku);
        jdbcTemplate.update("DELETE FROM store_inventory WHERE store_id = ? AND sku = ?", storeId, sku);
    }

    @Test
    void pessimisticWriteLockPreventsOversellingUnderConcurrentReservations() throws Exception {
        Long testStoreId = 9901L;
        String testSku = "LOCK-TEST-" + UUID.randomUUID().toString().substring(0, 6);
        try {
            inventoryService.addOrRestockItem(new AddStockRequest(testStoreId, testSku, "Concurrency Milk", 2, 1, 5));

            int threads = 6;
            CountDownLatch startGate = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(threads);
            List<Future<Boolean>> futures = new ArrayList<>();

            for (int i = 0; i < threads; i++) {
                final String orderRef = "ORD-LOCK-" + i + "-" + UUID.randomUUID().toString().substring(0, 4);
                Callable<Boolean> task = () -> {
                    startGate.await();
                    try {
                        inventoryService.reserveStock(new ReserveRequest(orderRef, testStoreId, testSku, 1));
                        return true;
                    } catch (RuntimeException ex) {
                        return false;
                    }
                };
                futures.add(pool.submit(task));
            }

            startGate.countDown();
            int successes = 0;
            for (Future<Boolean> f : futures) {
                if (Boolean.TRUE.equals(f.get())) {
                    successes++;
                }
            }
            pool.shutdown();

            StoreInventory after = inventoryRepo.findByStoreIdAndSku(testStoreId, testSku).orElseThrow();
            assertThat(successes).isEqualTo(2);
            assertThat(after.getAvailableStock()).isEqualTo(0);
            assertThat(after.getReservedStock()).isEqualTo(2);
        } finally {
            jdbcTemplate.update("DELETE FROM inventory_reservations WHERE store_id = ? AND sku = ?", testStoreId, testSku);
            jdbcTemplate.update("DELETE FROM inventory_ledger WHERE store_id = ? AND sku = ?", testStoreId, testSku);
            jdbcTemplate.update("DELETE FROM inventory_batches WHERE store_id = ? AND sku = ?", testStoreId, testSku);
            jdbcTemplate.update("DELETE FROM store_inventory WHERE store_id = ? AND sku = ?", testStoreId, testSku);
        }
    }
}

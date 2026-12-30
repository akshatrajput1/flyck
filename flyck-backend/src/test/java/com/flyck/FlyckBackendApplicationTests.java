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

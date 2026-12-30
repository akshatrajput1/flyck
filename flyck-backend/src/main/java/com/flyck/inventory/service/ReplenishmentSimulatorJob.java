package com.flyck.inventory.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.flyck.inventory.dto.ReplenishmentDtos.MarkInTransitRequest;
import com.flyck.inventory.dto.ReplenishmentDtos.ReceiveGrnRequest;
import com.flyck.inventory.entity.PurchaseOrder;
import com.flyck.inventory.entity.PurchaseOrder.PoStatus;
import com.flyck.inventory.repository.PurchaseOrderRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Dev/demo-only PO auto-fulfillment simulator.
 * Disabled by default (FLYCK_AUTO_FULFILL_POS=false) and hard-blocked in prod by DemoModeProdGuard.
 */
@Component
@ConditionalOnProperty(name = "flyck.auto-fulfill-pos", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class ReplenishmentSimulatorJob {

    private final PurchaseOrderRepository poRepo;
    private final ReplenishmentService replenishmentService;

    @Value("${flyck.auto-fulfill-pos-step-seconds:25}")
    private int stepSeconds;

    @Scheduled(fixedDelay = 15000)
    public void advanceOpenPurchaseOrders() {
        LocalDateTime cutoff = LocalDateTime.now().minusSeconds(Math.max(5, stepSeconds));
        List<PurchaseOrder> stale = poRepo.findStaleOpenForSimulator(PurchaseOrder.OPEN_STATUSES, cutoff);
        for (PurchaseOrder po : stale) {
            try {
                switch (po.getStatus()) {
                    case AUTO_CREATED -> replenishmentService.approvePo(po.getPoNumber());
                    case APPROVED -> replenishmentService.markInTransit(po.getPoNumber(), new MarkInTransitRequest(2, null));
                    case IN_TRANSIT, PARTIALLY_RECEIVED -> {
                        int remaining = Math.max(1, po.remainingQty());
                        replenishmentService.receiveGrn(po.getPoNumber(), new ReceiveGrnRequest(
                                remaining,
                                LocalDate.now().plusDays(14),
                                po.getUnitCost(),
                                null,
                                null
                        ));
                    }
                    default -> {
                    }
                }
            } catch (Exception ex) {
                log.debug("Auto-fulfill simulator skipped {} ({}): {}", po.getPoNumber(), po.getStatus(), ex.getMessage());
            }
        }
    }
}

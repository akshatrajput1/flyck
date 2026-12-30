package com.flyck.support;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import com.flyck.catalog.repository.ProductRepository;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.order.repository.OrderRepository;
import com.flyck.storage.LocalDevMediaStorageService;
import com.flyck.support.controller.SupportController;
import com.flyck.support.controller.SupportController.CreateTicketRequest;
import com.flyck.support.entity.SupportTicket;
import com.flyck.support.entity.SupportTicket.IssueType;
import com.flyck.support.entity.SupportTicket.TicketStatus;
import com.flyck.support.repository.SupportTicketRepository;
import com.flyck.support.service.ImageForensicsService;
import com.flyck.support.service.ImageForensicsService.ExifCheckResult;
import com.flyck.support.service.ImageForensicsService.ForensicAuditReport;
import com.flyck.support.service.ImageForensicsService.MultimodalCheckResult;
import com.flyck.support.service.ImageForensicsService.PhashCheckResult;
import com.flyck.support.service.ImageForensicsService.ProvenanceCheckResult;

class SupportPhotoClaimTriageTest {

    private static final class Fixture {
        final SupportTicketRepository ticketRepo = Mockito.mock(SupportTicketRepository.class);
        final OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        final ProductRepository productRepo = Mockito.mock(ProductRepository.class);
        final ImageForensicsService forensics = Mockito.mock(ImageForensicsService.class);
        final TransactionTemplate tx = Mockito.mock(TransactionTemplate.class);
        final SupportController controller = new SupportController(
                ticketRepo,
                orderRepo,
                productRepo,
                Mockito.mock(LocalDevMediaStorageService.class),
                forensics,
                tx);
        final Order order = Order.builder()
                .id(11L)
                .orderReference("ORD-CLAIM-1")
                .customerId(4L)
                .storeId(1L)
                .deliveryAddress("Bhilai")
                .deliveryLat(21.201)
                .deliveryLng(81.355)
                .totalAmount(new BigDecimal("60.00"))
                .paymentMethod(PaymentMethod.COD)
                .paymentStatus(PaymentStatus.PENDING)
                .status(OrderStatus.DELIVERED)
                .build();

        Fixture() {
            order.addItem(OrderItem.builder()
                    .sku("SKU-CLAIM")
                    .productName("Amul Taaza Toned Milk")
                    .unit("500 ml")
                    .quantity(1)
                    .unitPrice(new BigDecimal("60.00"))
                    .lineTotal(new BigDecimal("60.00"))
                    .build());
            Mockito.when(orderRepo.findByOrderReference("ORD-CLAIM-1")).thenReturn(Optional.of(order));
            Mockito.when(orderRepo.lockByOrderReference("ORD-CLAIM-1")).thenReturn(Optional.of(order));
            Mockito.when(productRepo.findBySku("SKU-CLAIM")).thenReturn(Optional.empty());
            Mockito.when(ticketRepo.existsByOrderReferenceAndSku("ORD-CLAIM-1", "SKU-CLAIM")).thenReturn(false);
            Mockito.when(ticketRepo.sumRefunds("ORD-CLAIM-1")).thenReturn(BigDecimal.ZERO);
            Mockito.when(ticketRepo.save(Mockito.any(SupportTicket.class))).thenAnswer(inv -> inv.getArgument(0));
            Mockito.when(tx.execute(Mockito.any())).thenAnswer(inv -> {
                TransactionCallback<?> cb = inv.getArgument(0);
                return cb.doInTransaction(Mockito.mock(TransactionStatus.class));
            });
        }

        void forensicsReturns(ForensicAuditReport report) {
            Mockito.when(forensics.runParallelForensics(
                    Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                    Mockito.any(IssueType.class), Mockito.anyString())).thenReturn(report);
        }
    }

    private static ForensicAuditReport report(int score, String tier, boolean videoChallenge) {
        return new ForensicAuditReport(
                new ExifCheckResult("Google Pixel 8", "2026-12-30T10:00:00Z", true, false),
                new PhashCheckResult("0000000000000000", false, 12),
                new ProvenanceCheckResult(0.12, false, "heuristic"),
                new MultimodalCheckResult("MANUAL_REVIEW", 0),
                score, tier, videoChallenge);
    }

    @Test
    void highRiskPhotoClaimCarriesDeterministicAiTriageSummary() {
        Fixture fx = new Fixture();
        fx.forensicsReturns(report(82, "HIGH", false));

        SupportTicket ticket = fx.controller.createTicket(4L, new CreateTicketRequest(
                "ORD-CLAIM-1", "SKU-CLAIM", IssueType.DAMAGED_ITEM,
                "Outer pack torn on arrival", null));

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(ticket.getAiIntent()).isEqualTo("DAMAGED_ITEM");
        assertThat(ticket.getAiPriority()).isEqualTo("HIGH");
        assertThat(ticket.getRiskFlag()).isEqualTo("HIGH_RISK_CLAIM");
        assertThat(ticket.getAiSummary())
                .contains("Photo claim (DAMAGED_ITEM)")
                .contains("Amul Taaza Toned Milk")
                .contains("ORD-CLAIM-1")
                .contains("risk 82/100 (HIGH)")
                .contains("Queued for dark-store 4-way visual audit")
                .hasSizeLessThanOrEqualTo(500);
        // HIGH risk claims must never be instant-refunded.
        assertThat(ticket.getRefundAmount()).isEqualByComparingTo("0.00");
    }

    @Test
    void videoChallengePhotoClaimGetsHighPriorityAndDistinctRiskFlag() {
        Fixture fx = new Fixture();
        fx.forensicsReturns(report(64, "LOW", true));

        SupportTicket ticket = fx.controller.createTicket(4L, new CreateTicketRequest(
                "ORD-CLAIM-1", "SKU-CLAIM", IssueType.LATE_DELIVERY,
                "Late delivery claim", null));

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.VIDEO_CHALLENGE_REQUIRED);
        assertThat(ticket.getAiPriority()).isEqualTo("HIGH");
        assertThat(ticket.getRiskFlag()).isEqualTo("VIDEO_CHALLENGE_REQUIRED");
        assertThat(ticket.getAiSummary())
                .contains("rotation video")
                .contains("risk 64/100 (LOW)");
    }

    @Test
    void lowRiskNonRefundableIssueKeepsLowPriorityAndPhotoClaimFlag() {
        Fixture fx = new Fixture();
        fx.forensicsReturns(report(18, "LOW", false));

        SupportTicket ticket = fx.controller.createTicket(4L, new CreateTicketRequest(
                "ORD-CLAIM-1", "SKU-CLAIM", IssueType.LATE_DELIVERY,
                "Delivered late", null));

        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.OPEN);
        assertThat(ticket.getAiPriority()).isEqualTo("LOW");
        assertThat(ticket.getRiskFlag()).isEqualTo("PHOTO_CLAIM");
        assertThat(ticket.getAiSummary()).contains("risk 18/100 (LOW)");
    }
}

package com.flyck.order;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import com.flyck.auth.entity.User;
import com.flyck.auth.repository.UserRepository;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.common.exception.GlobalExceptionHandler;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.order.controller.OrderController;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.Order.PaymentMethod;
import com.flyck.order.entity.Order.PaymentStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.order.repository.OrderRepository;
import com.flyck.order.service.GstInvoiceService;
import com.flyck.order.service.OrderService;
import com.flyck.realtime.service.OsrmRoutingService;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

class GstInvoiceServiceTest {

    private static final class Fixture {
        final OrderRepository orderRepo = Mockito.mock(OrderRepository.class);
        final UserRepository userRepo = Mockito.mock(UserRepository.class);
        final ProductRepository productRepo = Mockito.mock(ProductRepository.class);
        final InventoryBatchRepository batchRepo = Mockito.mock(InventoryBatchRepository.class);
        final DarkStoreRepository storeRepo = Mockito.mock(DarkStoreRepository.class);
        final GstInvoiceService service = new GstInvoiceService(
                orderRepo, userRepo, productRepo, batchRepo, storeRepo);
        final Order order;
        final User customer;
        final DarkStore store;

        Fixture() {
            LocalDateTime now = LocalDateTime.of(2026, 5, 1, 12, 0);
            OrderItem item = OrderItem.builder()
                    .id(1L)
                    .sku("SKU-MILK")
                    .productName("Amul Milk")
                    .unit("1L")
                    .quantity(1)
                    .unitPrice(new BigDecimal("118.00"))
                    .lineTotal(new BigDecimal("118.00"))
                    .verifiedBatchCode("BATCH-1")
                    .build();
            this.order = Order.builder()
                    .id(12L)
                    .orderReference("ORD-INV")
                    .customerId(5L)
                    .storeId(2L)
                    .deliveryAddress("12 MG Road, Lucknow")
                    .deliveryLat(26.8)
                    .deliveryLng(80.9)
                    .totalAmount(new BigDecimal("118.00"))
                    .deliveryFee(BigDecimal.ZERO)
                    .handlingFee(BigDecimal.ZERO)
                    .smallCartFee(BigDecimal.ZERO)
                    .surgeFee(BigDecimal.ZERO)
                    .discountAmount(BigDecimal.ZERO)
                    .riderTip(BigDecimal.ZERO)
                    .paymentMethod(PaymentMethod.ONLINE)
                    .paymentStatus(PaymentStatus.PAID)
                    .status(OrderStatus.DELIVERED)
                    .deliveryOtp("1234")
                    .items(List.of(item))
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            item.setOrder(order);
            this.customer = User.builder()
                    .id(5L).name("Asha Verma").email("asha@flyck.dev").phone("9999999999")
                    .passwordHash("x").role(User.Role.CUSTOMER).active(true)
                    .build();
            this.store = DarkStore.builder()
                    .id(2L).name("Flyck Gomti").area("Gomti Nagar")
                    .latitude(26.8).longitude(80.9).serviceRadiusKm(4.0).active(true).open(true)
                    .build();

            Mockito.when(orderRepo.findByOrderReference("ORD-INV")).thenReturn(Optional.of(order));
            Mockito.when(userRepo.findById(5L)).thenReturn(Optional.of(customer));
            Mockito.when(storeRepo.findById(2L)).thenReturn(Optional.of(store));
            Mockito.when(productRepo.findBySku("SKU-MILK")).thenReturn(Optional.of(
                    Product.builder()
                            .id(1L).sku("SKU-MILK").name("Amul Milk").category("Dairy")
                            .unit("1L").mrp(new BigDecimal("120.00"))
                            .sellingPrice(new BigDecimal("118.00"))
                            .gstRate(new BigDecimal("18.00"))
                            .build()));
        }
    }

    private static String extractPdfText(byte[] pdf) throws IOException {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(document);
        }
    }

    @Test
    void rendersValidPdfWithDemoGstinAndEqualCgstSgst() throws Exception {
        Fixture fx = new Fixture();

        byte[] pdf = fx.service.renderDeliveredInvoice("ORD-INV", 5L, "CUSTOMER");

        assertThat(pdf.length).isGreaterThan(100);
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        String text = extractPdfText(pdf);
        assertThat(text).contains("FLYCK TAX INVOICE");
        assertThat(text).contains("DEMO GSTIN");
        assertThat(text).contains("CGST INR 9.00");
        assertThat(text).contains("SGST INR 9.00");
        assertThat(text).contains("Grand total INR 118.00");

        // Admin can also fetch the same invoice; rendering path is valid for another caller role.
        byte[] adminPdf = fx.service.renderDeliveredInvoice("ORD-INV", 999L, "ADMIN");
        assertThat(new String(adminPdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }

    @Test
    void invoiceEndpointReturnsPdfForOwnerAndMapsOwnershipStatusErrors() {
        Fixture fx = new Fixture();
        OrderController controller = new OrderController(
                Mockito.mock(OrderService.class),
                fx.orderRepo,
                fx.storeRepo,
                Mockito.mock(OsrmRoutingService.class));
        ReflectionTestUtils.setField(controller, "gstInvoiceService", fx.service);
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<byte[]> ok = controller.downloadInvoice("ORD-INV", 5L, "CUSTOMER");
        assertThat(ok.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ok.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(ok.getHeaders().getFirst("Content-Disposition"))
                .contains("attachment")
                .contains("ORD-INV.pdf");
        assertThat(ok.getBody()).isNotNull();
        assertThat(new String(ok.getBody(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");

        Throwable denied = catchThrowable(() -> controller.downloadInvoice("ORD-INV", 999L, "CUSTOMER"));
        assertThat(denied).isInstanceOf(AccessDeniedException.class);
        assertThat(handler.handleAccessDenied((AccessDeniedException) denied).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        fx.order.setStatus(OrderStatus.PACKED);
        Throwable notDelivered = catchThrowable(() -> controller.downloadInvoice("ORD-INV", 5L, "CUSTOMER"));
        assertThat(notDelivered).isInstanceOf(IllegalStateException.class);
        assertThat(handler.handleConflict((IllegalStateException) notDelivered).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        Mockito.when(fx.orderRepo.findByOrderReference("ORD-MISSING")).thenReturn(Optional.empty());
        Throwable missing = catchThrowable(() -> controller.downloadInvoice("ORD-MISSING", 5L, "CUSTOMER"));
        assertThat(missing).isInstanceOf(IllegalArgumentException.class);
        assertThat(handler.handleBadRequest((IllegalArgumentException) missing).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }
}

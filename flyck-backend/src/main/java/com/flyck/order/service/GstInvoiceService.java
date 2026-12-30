package com.flyck.order.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import com.flyck.auth.entity.User;
import com.flyck.auth.repository.UserRepository;
import com.flyck.catalog.entity.Product;
import com.flyck.catalog.repository.ProductRepository;
import com.flyck.inventory.repository.InventoryBatchRepository;
import com.flyck.order.entity.Order;
import com.flyck.order.entity.Order.OrderStatus;
import com.flyck.order.entity.OrderItem;
import com.flyck.order.repository.OrderRepository;
import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class GstInvoiceService {

    static final String DEMO_GSTIN = "DEMO GSTIN";
    private static final String HSN_PLACEHOLDER = "HSN-PENDING";

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final ProductRepository productRepository;
    private final InventoryBatchRepository batchRepository;
    private final DarkStoreRepository storeRepository;

    public byte[] renderDeliveredInvoice(String orderRef, Long userId, String role) {
        Order order = orderRepository.findByOrderReference(orderRef)
                .orElseThrow(() -> new IllegalArgumentException("Order not found: " + orderRef));
        boolean admin = role != null && "ADMIN".equalsIgnoreCase(role);
        if (!admin && (userId == null || !userId.equals(order.getCustomerId()))) {
            throw new AccessDeniedException("Invoice is available only to the customer or an admin");
        }
        if (order.getStatus() != OrderStatus.DELIVERED) {
            throw new IllegalStateException("A GST invoice is available only after the order is delivered");
        }
        User customer = userRepository.findById(order.getCustomerId()).orElse(null);
        DarkStore store = storeRepository.findById(order.getStoreId()).orElse(null);
        return render(order, customer, store);
    }

    byte[] render(Order order, User customer, DarkStore store) {
        List<String> lines = new ArrayList<>();
        lines.add("FLYCK TAX INVOICE");
        lines.add("Invoice " + invoiceNumber(order));
        lines.add("Order " + order.getOrderReference());
        lines.add("Delivery recorded " + (order.getUpdatedAt() != null ? order.getUpdatedAt() : order.getCreatedAt()));
        lines.add("");
        lines.add("Seller");
        lines.add(store != null ? store.getName() + ", " + store.getArea() : "Flyck dark store " + order.getStoreId());
        lines.add("GSTIN " + DEMO_GSTIN);
        lines.add("");
        lines.add("Bill to");
        lines.add(customer != null ? customer.getName() : "Customer " + order.getCustomerId());
        lines.add(ascii(order.getDeliveryAddress()));
        lines.add("");
        lines.add("Lines are GST-inclusive. CGST and SGST are each half of the line tax.");
        lines.add(String.format("%-16s %-12s %4s %6s %10s %8s %8s %8s",
                "SKU", "Batch", "Qty", "GST%", "Taxable", "CGST", "SGST", "Total"));

        BigDecimal taxableSum = BigDecimal.ZERO;
        BigDecimal cgstSum = BigDecimal.ZERO;
        BigDecimal sgstSum = BigDecimal.ZERO;
        if (order.getItems() != null) {
            for (OrderItem item : order.getItems()) {
                BigDecimal rate = gstRate(item.getSku());
                BigDecimal line = money(item.getLineTotal());
                BigDecimal taxable = line.multiply(BigDecimal.valueOf(100))
                        .divide(BigDecimal.valueOf(100).add(rate), 2, RoundingMode.HALF_UP);
                BigDecimal tax = line.subtract(taxable);
                BigDecimal half = tax.divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
                BigDecimal otherHalf = tax.subtract(half);
                taxableSum = taxableSum.add(taxable);
                cgstSum = cgstSum.add(half);
                sgstSum = sgstSum.add(otherHalf);
                lines.add(String.format("%-16s %-12s %4d %5s%% %10s %8s %8s %8s",
                        clip(item.getSku(), 16),
                        clip(batchCode(item), 12),
                        item.getQuantity() != null ? item.getQuantity() : 0,
                        rate.stripTrailingZeros().toPlainString(),
                        taxable.toPlainString(),
                        half.toPlainString(),
                        otherHalf.toPlainString(),
                        line.toPlainString()));
                lines.add("  " + ascii(item.getProductName()) + "  " + HSN_PLACEHOLDER);
            }
        }
        lines.add("");
        lines.add("Item taxable INR " + taxableSum.toPlainString());
        lines.add("CGST INR " + cgstSum.toPlainString() + "    SGST INR " + sgstSum.toPlainString());
        lines.add("Delivery fee INR " + money(order.getDeliveryFee()).toPlainString());
        lines.add("Handling fee INR " + money(order.getHandlingFee()).toPlainString());
        lines.add("Small cart fee INR " + money(order.getSmallCartFee()).toPlainString());
        lines.add("Surge fee INR " + money(order.getSurgeFee()).toPlainString());
        lines.add("Coupon " + (order.getCouponCode() != null ? order.getCouponCode() : "none")
                + " discount INR " + money(order.getDiscountAmount()).toPlainString());
        lines.add("Rider tip INR " + money(order.getRiderTip()).toPlainString());
        lines.add("Grand total INR " + money(order.getTotalAmount()).toPlainString());
        lines.add("This invoice uses " + DEMO_GSTIN + " and is not a filing document.");
        return toPdf(lines);
    }

    private BigDecimal gstRate(String sku) {
        return productRepository.findBySku(sku)
                .map(Product::getGstRate)
                .filter(rate -> rate != null && rate.signum() >= 0)
                .orElse(new BigDecimal("5.00"));
    }

    private String batchCode(OrderItem item) {
        if (item.getVerifiedBatchCode() != null && !item.getVerifiedBatchCode().isBlank()) {
            return item.getVerifiedBatchCode();
        }
        if (item.getBatchId() == null) {
            return "-";
        }
        return batchRepository.findById(item.getBatchId())
                .map(batch -> batch.getBatchCode() != null ? batch.getBatchCode() : "-")
                .orElse("-");
    }

    private static String invoiceNumber(Order order) {
        int year = order.getCreatedAt() != null ? order.getCreatedAt().getYear() : java.time.Year.now().getValue();
        String idPart = order.getId() != null ? String.format("%06d", order.getId()) : order.getOrderReference();
        return "FLK-" + year + "-" + idPart;
    }

    private static BigDecimal money(BigDecimal value) {
        return value == null ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP) : value.setScale(2, RoundingMode.HALF_UP);
    }

    private static String clip(String value, int max) {
        String clean = ascii(value);
        return clean.length() <= max ? clean : clean.substring(0, max);
    }

    private static String ascii(String value) {
        if (value == null || value.isBlank()) {
            return "-";
        }
        StringBuilder out = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            out.append(c >= 32 && c <= 126 ? c : ' ');
        }
        return out.toString().trim();
    }

    private static byte[] toPdf(List<String> lines) {
        try (PDDocument document = new PDDocument()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDPageContentStream stream = new PDPageContentStream(document, page);
            float y = 800;
            boolean first = true;
            for (String line : lines) {
                if (y < 48) {
                    stream.close();
                    page = new PDPage(PDRectangle.A4);
                    document.addPage(page);
                    stream = new PDPageContentStream(document, page);
                    y = 800;
                }
                stream.beginText();
                stream.setFont(first ? bold : font, first ? 14 : 9);
                stream.newLineAtOffset(36, y);
                stream.showText(line == null ? "" : line);
                stream.endText();
                y -= first ? 22 : 12;
                first = false;
            }
            stream.close();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new IllegalStateException("Could not render the GST invoice", ex);
        }
    }
}

package com.flyck.support.dto;

import java.math.BigDecimal;
import java.util.List;

import com.flyck.support.entity.SupportTicket;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Slim, typed payloads exchanged between the Support drawer, the AI agent loop
 * and the Admin Support Queue. Never carries credentials or cross-user rows.
 */
public final class SupportChatDtos {

    private SupportChatDtos() {
    }

    public record CreateSessionRequest(@Size(max = 64) String activeOrderRef) {
    }

    public record SendMessageRequest(@NotBlank @Size(max = 600) String message, Boolean escalate) {
    }

    public record ConfirmCancelRequest(@NotBlank @Size(max = 64) String orderRef) {
    }

    public record PolicySource(String topic, String title, double score) {
    }

    public record OrderStatusCard(
            String type,
            String orderReference,
            String status,
            String paymentStatus,
            String paymentMethod,
            BigDecimal totalAmount,
            BigDecimal refundedAmount,
            int itemCount,
            String etaText,
            boolean cancellable,
            boolean invoiceAvailable,
            boolean delivered,
            String createdAt) {
    }

    public record RestockEtaCard(
            String type,
            String sku,
            String productName,
            boolean inStock,
            int availableStock,
            String restockStatus,
            int openPoQuantity,
            String expectedEta,
            String message) {
    }

    public record RefundStatusCard(
            String type,
            String orderReference,
            String paymentStatus,
            BigDecimal refundedAmount,
            String refundStatus,
            String refundId,
            String message) {
    }

    public record InvoiceCard(
            String type,
            String orderReference,
            boolean available,
            String downloadPath,
            String message) {
    }

    public record CancelConfirmCard(
            String type,
            String orderReference,
            boolean cancellable,
            String orderStatus,
            BigDecimal refundPreview,
            String confirmEndpoint,
            String confirmLabel,
            String message) {
    }

    public record ClaimPromptCard(
            String type,
            String orderReference,
            String sku,
            String productName,
            String issueType,
            boolean eligible,
            String prompt,
            String uploadEndpoint,
            String videoEndpoint,
            String mediaCategory,
            String message) {
    }

    public record TicketCard(
            String type,
            String ticketRef,
            String orderReference,
            String issueType,
            String status,
            BigDecimal refundAmount,
            String aiSummary,
            String aiIntent,
            String aiPriority,
            String riskFlag,
            String resolutionNote,
            String createdAt) {
    }

    public record TicketListCard(String type, List<TicketCard> tickets, int count) {
    }

    public record EscalationProposalCard(
            String type,
            String priority,
            String riskFlag,
            List<String> reasons,
            String ticketRef,
            String message) {
    }

    public record TurnResponse(
            Long sessionId,
            String sessionStatus,
            String reply,
            boolean fallback,
            String fallbackReason,
            List<Object> cards,
            List<PolicySource> sources,
            String priority,
            String riskFlag,
            boolean escalated,
            String ticketRef,
            List<String> suggestedPrompts,
            String createdAt) {
    }

    public record SessionMessage(Long id, String role, String content, Object metadata, String createdAt) {
    }

    public record SessionResponse(
            Long sessionId,
            String status,
            String activeOrderRef,
            Long escalatedTicketId,
            List<SessionMessage> messages,
            String createdAt,
            String updatedAt) {
    }

    public record TranscriptMessage(String role, String content, String createdAt) {
    }

    /**
     * Admin queue view: every SupportTicket column plus AI triage fields and a
     * short chat transcript preview linked through chat_session_id.
     */
    public record AdminTicketView(
            Long id,
            String ticketRef,
            String orderReference,
            Long customerId,
            String sku,
            String productName,
            String issueType,
            String description,
            BigDecimal refundAmount,
            String status,
            String resolutionNote,
            String catalogPhotoUrl,
            String packedBagPhotoUrl,
            String deliveryPhotoUrl,
            String claimPhotoKey,
            String claimPhotoUrl,
            String rotationVideoKey,
            String rotationVideoUrl,
            String exifDeviceModel,
            String exifCapturedAt,
            Boolean exifVerified,
            String imagePhash,
            Boolean phashDuplicateFlag,
            Integer phashMinDistance,
            Double aiProvenanceScore,
            Boolean aiTamperFlag,
            String multimodalVerdict,
            Integer riskScore,
            String riskTier,
            Boolean requiresVideoChallenge,
            String aiSummary,
            String aiIntent,
            String aiPriority,
            String riskFlag,
            String toolTraceJson,
            Long chatSessionId,
            List<TranscriptMessage> transcript,
            String createdAt) {

        public static AdminTicketView from(SupportTicket t, List<TranscriptMessage> transcript) {
            return new AdminTicketView(
                    t.getId(),
                    t.getTicketRef(),
                    t.getOrderReference(),
                    t.getCustomerId(),
                    t.getSku(),
                    t.getProductName(),
                    t.getIssueType() != null ? t.getIssueType().name() : null,
                    t.getDescription(),
                    t.getRefundAmount(),
                    t.getStatus() != null ? t.getStatus().name() : null,
                    t.getResolutionNote(),
                    t.getCatalogPhotoUrl(),
                    t.getPackedBagPhotoUrl(),
                    t.getDeliveryPhotoUrl(),
                    t.getClaimPhotoKey(),
                    t.getClaimPhotoUrl(),
                    t.getRotationVideoKey(),
                    t.getRotationVideoUrl(),
                    t.getExifDeviceModel(),
                    t.getExifCapturedAt(),
                    t.getExifVerified(),
                    t.getImagePhash(),
                    t.getPhashDuplicateFlag(),
                    t.getPhashMinDistance(),
                    t.getAiProvenanceScore(),
                    t.getAiTamperFlag(),
                    t.getMultimodalVerdict(),
                    t.getRiskScore(),
                    t.getRiskTier(),
                    t.getRequiresVideoChallenge(),
                    t.getAiSummary(),
                    t.getAiIntent(),
                    t.getAiPriority(),
                    t.getRiskFlag(),
                    t.getToolTraceJson(),
                    t.getChatSessionId(),
                    transcript != null ? transcript : List.of(),
                    t.getCreatedAt() != null ? t.getCreatedAt().toString() : null
            );
        }
    }
}

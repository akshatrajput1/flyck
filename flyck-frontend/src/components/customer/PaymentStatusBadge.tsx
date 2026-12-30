import type { PaymentSummaryDto } from "../../api/payments";

interface PaymentStatusBadgeProps {
  summary?: PaymentSummaryDto | null;
  fallbackTxnId?: string | null;
}

export default function PaymentStatusBadge({ summary, fallbackTxnId }: PaymentStatusBadgeProps) {
  const payId = summary?.gatewayPaymentId || fallbackTxnId;
  const refundStatus = summary?.refundStatus;

  if (!payId && !refundStatus) {
    return null;
  }

  return (
    <div className="flex flex-wrap items-center gap-1.5 text-[10px] tabular-nums">
      {payId && (
        <span className="px-2 py-0.5 rounded-full bg-[var(--surface-3)] text-[var(--ink-secondary)] font-mono">
          {payId}
        </span>
      )}
      {refundStatus && (
        <span
          className={`px-2 py-0.5 rounded-full font-bold ${
            refundStatus === "PROCESSED"
              ? "bg-[var(--accent)] text-[var(--accent-ink)]"
              : refundStatus === "FAILED"
                ? "bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)]"
                : "bg-[var(--accent-soft)] text-[var(--ink-primary)] border border-[var(--accent-border-safe)]"
          }`}
        >
          Refund: {refundStatus}
        </span>
      )}
    </div>
  );
}

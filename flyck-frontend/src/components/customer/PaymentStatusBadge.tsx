import type { PaymentSummaryDto } from "../../api/payments";

interface PaymentStatusBadgeProps {
  summary?: PaymentSummaryDto | null;
  fallbackTxnId?: string | null;
}

function refundLabel(status: string): string {
  const lower = status.replace(/_/g, " ").toLowerCase();
  return lower.charAt(0).toUpperCase() + lower.slice(1);
}

export default function PaymentStatusBadge({ summary, fallbackTxnId }: PaymentStatusBadgeProps) {
  const payId = summary?.gatewayPaymentId || fallbackTxnId;
  const refundStatus = summary?.refundStatus;

  if (!payId && !refundStatus) {
    return null;
  }

  const tone =
    refundStatus === "PROCESSED"
      ? "bg-[var(--brand-soft)] text-[var(--brand-ink)]"
      : refundStatus === "FAILED"
        ? "bg-[var(--status-danger-soft)] text-[var(--status-danger)]"
        : "bg-[var(--status-warn-soft)] text-[var(--ink-primary)]";

  return (
    <div className="flex flex-wrap items-center gap-1.5 text-[11px]">
      {payId && (
        <span className="num-slashed inline-flex h-6 items-center whitespace-nowrap rounded-full bg-[var(--surface-3)] px-2.5 font-mono text-[var(--ink-secondary)]">
          {payId}
        </span>
      )}
      {refundStatus && (
        <span
          className={`inline-flex h-6 items-center whitespace-nowrap rounded-full px-2.5 font-semibold ${tone}`}
        >
          Refund {refundLabel(refundStatus)}
        </span>
      )}
    </div>
  );
}

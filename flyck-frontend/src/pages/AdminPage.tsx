import { useEffect, useState, useCallback, type ReactNode } from "react";
import {
  CheckCircle2,
  XCircle,
  Image as ImageIcon,
  Video,
  Radio,
  MessageSquare,
  ShieldAlert,
  CheckCheck,
} from "lucide-react";
import { apiFetch, getErrorMessage } from "../api/client";
import { useStompTopic } from "../hooks/useStompTopic";
import { useToast } from "../components/Toast";
import AnimatedNumber from "../components/ui/AnimatedNumber";
import HoldToConfirmButton from "../components/ui/HoldToConfirmButton";
import ReplenishmentPanel from "../components/admin/ReplenishmentPanel";
import SegmentedTabs from "../motion/SegmentedTabs";
import type {
  AdminDashboardMetrics,
  AdminSupportEvent,
  AdminSupportTicket,
  Coupon,
  DarkStore,
} from "../types/flyck";

type TicketAction = "APPROVE" | "RESOLVE" | "REJECT";

interface OpsMetricsSnapshot {
  heldReservations: number;
  quarantinedExpiredBatches: number;
  outOfStockSkus: number;
  openPurchaseOrders: number;
  openPurchaseOrderValueInr: number | string;
  paymentWebhookFailures: number;
  refundFailures: number;
  aiSupportEscalations: number;
  aiChatCount: number;
  aiChatAvgLatencyMs: number;
  aiChatMaxLatencyMs: number;
  dishToCartCount: number;
  dishToCartAvgLatencyMs: number;
  dishToCartMaxLatencyMs: number;
  capturedAt: string;
}

function OpsTile({ label, value, hint }: { label: string; value: ReactNode; hint?: string }) {
  return (
    <div className="p-3 rounded-[14px] bg-[var(--surface-3)] border apple-hairline">
      <div className="text-[11px] text-[var(--ink-secondary)]">{label}</div>
      <div className="num-slashed text-lg font-bold text-[var(--ink-primary)] mt-0.5">{value}</div>
      {hint && <div className="num-slashed text-[10px] text-[var(--ink-muted)] mt-0.5">{hint}</div>}
    </div>
  );
}

function priorityBadgeClass(priority?: string | null): string {
  const p = (priority ?? "").toUpperCase();
  if (p === "HIGH") return "bg-[var(--status-danger-soft)] text-[var(--status-danger)]";
  if (p === "MEDIUM") return "bg-[var(--status-warn-soft)] text-[var(--status-warn)]";
  return "bg-[var(--surface-3)] text-[var(--ink-secondary)]";
}

export default function AdminPage() {
  const { showToast } = useToast();
  const [activeTab, setActiveTab] = useState<"overview" | "replenishment" | "support">("overview");
  const [metrics, setMetrics] = useState<AdminDashboardMetrics | null>(null);
  const [opsMetrics, setOpsMetrics] = useState<OpsMetricsSnapshot | null>(null);
  const [stores, setStores] = useState<DarkStore[]>([]);
  const [coupons, setCoupons] = useState<Coupon[]>([]);
  const [tickets, setTickets] = useState<AdminSupportTicket[]>([]);
  const [liveEvent, setLiveEvent] = useState<AdminSupportEvent | null>(null);
  const [surgeDraft, setSurgeDraft] = useState<Record<number, string>>({});
  const [refundDraft, setRefundDraft] = useState<Record<string, string>>({});
  const [newCoupon, setNewCoupon] = useState({
    code: "",
    title: "",
    discountType: "FLAT" as "FLAT" | "PERCENT",
    discountValue: "50",
    minOrderAmount: "199",
  });
  const [importJson, setImportJson] = useState("");
  const [importing, setImporting] = useState(false);
  const [importSummary, setImportSummary] = useState("");
  const [error, setError] = useState("");

  const refreshTickets = useCallback(async () => {
    try {
      const tk = await apiFetch<AdminSupportTicket[]>("/admin/support/tickets");
      setTickets(tk);
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  }, []);

  const refreshAll = useCallback(async () => {
    try {
      const [m, st, cp, tk, ops] = await Promise.all([
        apiFetch<AdminDashboardMetrics>("/admin/dashboard"),
        apiFetch<DarkStore[]>("/admin/stores"),
        apiFetch<Coupon[]>("/coupons"),
        apiFetch<AdminSupportTicket[]>("/admin/support/tickets"),
        apiFetch<OpsMetricsSnapshot>("/admin/ops-metrics"),
      ]);
      setMetrics(m);
      setStores(st);
      setCoupons(cp);
      setTickets(tk);
      setOpsMetrics(ops);
      setError("");
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  }, []);

  useEffect(() => {
    let active = true;
    Promise.all([
      apiFetch<AdminDashboardMetrics>("/admin/dashboard"),
      apiFetch<DarkStore[]>("/admin/stores"),
      apiFetch<Coupon[]>("/coupons"),
      apiFetch<AdminSupportTicket[]>("/admin/support/tickets"),
      apiFetch<OpsMetricsSnapshot>("/admin/ops-metrics"),
    ])
      .then(([m, st, cp, tk, ops]) => {
        if (!active) return;
        setMetrics(m);
        setStores(st);
        setCoupons(cp);
        setTickets(tk);
        setOpsMetrics(ops);
        setError("");
      })
      .catch((err: unknown) => {
        if (active) setError(getErrorMessage(err));
      });
    return () => {
      active = false;
    };
  }, []);

  // Live support-queue stream; falls back to polling only while the STOMP socket is down.
  const { connected: supportStreamConnected } = useStompTopic<AdminSupportEvent>(
    "/topic/admin/support",
    (evt) => {
      setLiveEvent(evt);
      void refreshTickets();
    },
  );

  useEffect(() => {
    if (supportStreamConnected) return;
    const interval = window.setInterval(() => void refreshTickets(), 10000);
    return () => window.clearInterval(interval);
  }, [supportStreamConnected, refreshTickets]);

  const updateStoreOps = async (store: DarkStore, open: boolean, surgeFee: number) => {
    try {
      await apiFetch(`/admin/stores/${store.id}/operations`, {
        method: "POST",
        body: JSON.stringify({ open, surgeFee, surgeReason: surgeFee > 0 ? "High demand" : null }),
      });
      showToast(`Updated ${store.name}`);
      await refreshAll();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  };

  const handleResolveTicket = async (ticket: AdminSupportTicket, action: TicketAction) => {
    const amt = Math.max(0, Number(refundDraft[ticket.ticketRef] ?? "50") || 0);
    const approveRefund = action === "APPROVE";
    const resolutionNote =
      action === "APPROVE"
        ? `Approved ₹${amt} refund`
        : action === "RESOLVE"
          ? "Resolved without refund"
          : "Declined after review";
    try {
      await apiFetch(`/admin/support/tickets/${ticket.ticketRef}/resolve`, {
        method: "POST",
        body: JSON.stringify({
          approveRefund,
          refundAmount: approveRefund ? amt : 0,
          resolutionNote,
        }),
      });
      showToast(`Resolved ${ticket.ticketRef}`);
      await refreshAll();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  };

  const handleBulkImport = async () => {
    setError("");
    setImportSummary("");
    let parsed: unknown;
    try {
      parsed = JSON.parse(importJson);
    } catch {
      setError("Invalid JSON payload for bulk catalog import.");
      return;
    }
    const items = Array.isArray(parsed)
      ? parsed
      : typeof parsed === "object" && parsed !== null && "items" in parsed
        ? (parsed as { items: unknown }).items
        : null;
    if (!Array.isArray(items) || items.length === 0 || items.length > 500) {
      setError("Provide a JSON array of 1 to 500 SKU objects (or { \"items\": [...] }).");
      return;
    }
    setImporting(true);
    try {
      const res = await apiFetch<{ importedCount: number }>("/admin/catalog/import", {
        method: "POST",
        body: JSON.stringify({ items }),
      });
      setImportSummary(`Imported ${res.importedCount} SKU(s) and updated embeddings.`);
      showToast(`Imported ${res.importedCount} SKU(s)`);
      await refreshAll();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setImporting(false);
    }
  };

  const openTicketCount = tickets.filter(
    (tk) => tk.status === "OPEN" || tk.status === "VIDEO_CHALLENGE_REQUIRED",
  ).length;

  return (
    <main className="max-w-[1440px] mx-auto px-3 sm:px-6 py-6 space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-4">
        <div className="min-w-0">
          <p className="text-xs font-semibold uppercase tracking-wider text-[var(--accent-text-safe)]">
            Operations &amp; Support
          </p>
          <h1 className="font-display text-2xl sm:text-3xl font-bold text-[var(--ink-primary)]">
            Admin Control Center
          </h1>
        </div>
        <div className="-m-1 max-w-[calc(100%+0.5rem)] overflow-x-auto p-1">
          <SegmentedTabs
            label="Admin sections"
            idPrefix="admin"
            value={activeTab}
            onChange={(id) => setActiveTab(id as "overview" | "replenishment" | "support")}
            tabs={[
              { id: "overview", label: "Overview & Ops" },
              { id: "replenishment", label: "Replenishment & POs" },
              { id: "support", label: openTicketCount > 0 ? `Support Queue (${openTicketCount})` : "Support Queue" },
            ]}
          />
        </div>
      </div>

      {activeTab === "replenishment" && (
        <div role="tabpanel" id="admin-panel-replenishment" aria-labelledby="admin-tab-replenishment">
          <ReplenishmentPanel />
        </div>
      )}

      {activeTab === "support" && (
        <div role="tabpanel" id="admin-panel-support" aria-labelledby="admin-tab-support" className="space-y-6">
          {error && (
            <div role="alert" className="p-3.5 rounded-[14px] bg-[var(--status-danger-soft)] text-[var(--status-danger)] text-xs font-medium">
              {error}
            </div>
          )}
          <section className="apple-card rounded-[20px] p-5 space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="min-w-0">
                <h2 className="num-slashed text-sm font-bold text-[var(--ink-primary)] inline-flex items-center gap-2">
                  <ShieldAlert className="w-4 h-4 shrink-0 text-[var(--accent-text-safe)]" />
                  Support Queue ({tickets.length})
                </h2>
                <p className="text-xs text-[var(--ink-secondary)] mt-0.5">
                  AI-triaged tickets with forensic evidence and CP5-safe partial refunds.
                </p>
              </div>
              <div className="flex flex-wrap items-center gap-2 text-[11px] font-semibold">
                <span
                  className={`inline-flex shrink-0 items-center gap-1 px-2.5 h-7 rounded-full border apple-hairline ${
                    supportStreamConnected
                      ? "bg-[var(--status-success-soft)] text-[var(--status-success)]"
                      : "bg-[var(--surface-3)] text-[var(--ink-secondary)]"
                  }`}
                >
                  <Radio className={`w-3 h-3 ${supportStreamConnected ? "animate-pulse" : ""}`} />
                  {supportStreamConnected ? "Live stream" : "Polling fallback"}
                </span>
                {liveEvent && (
                  <span className="num-slashed inline-flex max-w-full items-center gap-1 px-2.5 h-7 rounded-full bg-[var(--accent-soft)] text-[var(--accent-text-safe)] truncate sm:max-w-[260px]">
                    {liveEvent.type.replaceAll("_", " ")} • {liveEvent.ticketRef}
                  </span>
                )}
              </div>
            </div>
            {tickets.length === 0 ? (
              <p className="text-xs text-[var(--ink-secondary)]">No support tickets logged.</p>
            ) : (
              <div className="space-y-4 text-xs">
                {tickets.map((tk) => (
                  <div key={tk.ticketRef} className="p-4 rounded-[16px] bg-[var(--surface-3)] space-y-3">
                    <div className="flex flex-wrap items-start justify-between gap-2">
                      <div className="min-w-0 space-y-1.5">
                        <div className="num-slashed font-semibold text-[var(--ink-primary)] flex flex-wrap items-center gap-2 break-words">
                          <span>
                            {tk.ticketRef} • {tk.orderReference} • {tk.issueType.replaceAll("_", " ")}
                          </span>
                          <span
                            className={`inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[10px] font-bold uppercase ${priorityBadgeClass(tk.aiPriority)}`}
                          >
                            {tk.aiPriority ?? "LOW"}
                          </span>
                          {tk.riskFlag && tk.riskFlag !== "NONE" && (
                            <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-[10px] font-bold bg-[var(--status-danger-soft)] text-[var(--status-danger)]">
                              <ShieldAlert className="w-3 h-3" /> {tk.riskFlag.replaceAll("_", " ")}
                            </span>
                          )}
                        </div>
                        <div className="num-slashed text-[var(--ink-secondary)] mt-0.5 break-words">
                          {tk.productName} • Status: {tk.status} • Risk {tk.riskScore ?? 0}/100 ({tk.riskTier ?? "LOW"})
                          {tk.aiIntent ? ` • Intent: ${tk.aiIntent}` : ""}
                        </div>
                        {tk.aiSummary && (
                          <div className="p-2.5 rounded-[10px] bg-[var(--surface-1)] border apple-hairline text-[var(--ink-primary)]">
                            <span className="font-semibold text-[10px] uppercase tracking-wider text-[var(--ink-secondary)] block mb-0.5">
                              AI summary
                            </span>
                            {tk.aiSummary}
                          </div>
                        )}
                      </div>
                      {(tk.status === "OPEN" || tk.status === "VIDEO_CHALLENGE_REQUIRED") && (
                        <div className="flex flex-wrap items-center gap-2">
                          <input
                            type="number"
                            min="0"
                            value={refundDraft[tk.ticketRef] ?? "50"}
                            onChange={(e) => setRefundDraft({ ...refundDraft, [tk.ticketRef]: e.target.value })}
                            className="input-field w-24 h-11 shrink-0 px-2 rounded-[8px] num-slashed"
                            aria-label={`Refund amount for ${tk.ticketRef}`}
                          />
                          <button
                            type="button"
                            onClick={() => void handleResolveTicket(tk, "APPROVE")}
                            className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full apple-btn-primary px-4 font-semibold inline-flex items-center gap-1 cursor-pointer"
                          >
                            <CheckCircle2 className="w-3.5 h-3.5" /> Approve / Refund
                          </button>
                          <button
                            type="button"
                            onClick={() => void handleResolveTicket(tk, "RESOLVE")}
                            className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full bg-[var(--surface-1)] border apple-hairline px-4 text-[var(--ink-primary)] font-semibold inline-flex items-center gap-1 cursor-pointer"
                          >
                            <CheckCheck className="w-3.5 h-3.5" /> Resolve
                          </button>
                          <HoldToConfirmButton
                            label="Hold to reject"
                            holdingLabel="Keep holding…"
                            confirmedLabel="Rejected"
                            icon={<XCircle className="w-3.5 h-3.5" />}
                            onConfirm={() => void handleResolveTicket(tk, "REJECT")}
                            className="h-11 shrink-0 whitespace-nowrap px-4"
                          />
                        </div>
                      )}
                    </div>

                    {tk.transcript && tk.transcript.length > 0 && (
                      <div className="p-2.5 rounded-[10px] bg-[var(--surface-1)] border apple-hairline space-y-1">
                        <div className="text-[10px] font-semibold uppercase tracking-wider text-[var(--ink-secondary)] inline-flex items-center gap-1">
                          <MessageSquare className="w-3 h-3" /> Chat transcript preview
                        </div>
                        <div className="space-y-1 max-h-40 overflow-y-auto">
                          {tk.transcript.map((m, idx) => (
                            <div key={idx} className="text-[11px] leading-snug">
                              <span className="font-semibold text-[var(--ink-secondary)] mr-1">
                                {m.role === "USER" ? "Customer" : m.role === "ASSISTANT" ? "Assistant" : m.role}:
                              </span>
                              <span className="text-[var(--ink-primary)]">{m.content}</span>
                            </div>
                          ))}
                        </div>
                      </div>
                    )}

                    <div className="grid grid-cols-2 sm:grid-cols-4 gap-2">
                      {[
                        { label: "Catalog", url: tk.catalogPhotoUrl },
                        { label: "Packed bag", url: tk.packedBagPhotoUrl },
                        { label: "Delivery", url: tk.deliveryPhotoUrl },
                        { label: "Claim", url: tk.claimPhotoUrl },
                      ].map((panel) => (
                        <div key={panel.label} className="p-2 rounded-[10px] bg-[var(--surface-1)] border apple-hairline space-y-1">
                          <div className="text-[10px] font-semibold text-[var(--ink-secondary)]">{panel.label}</div>
                          {panel.url ? (
                            <img src={panel.url} alt={panel.label} className="w-full h-20 object-cover rounded-[6px]" />
                          ) : (
                            <div className="h-20 rounded-[6px] bg-[var(--surface-3)] flex items-center justify-center text-[var(--ink-muted)]">
                              <ImageIcon className="w-4 h-4" />
                            </div>
                          )}
                        </div>
                      ))}
                    </div>

                    {tk.rotationVideoUrl && (
                      <div className="space-y-1">
                        <div className="text-[10px] font-semibold text-[var(--ink-secondary)] inline-flex items-center gap-1">
                          <Video className="w-3 h-3" /> 3-second rotation video
                        </div>
                        <video src={tk.rotationVideoUrl} controls className="w-full max-h-40 rounded-[10px] bg-black" />
                      </div>
                    )}
                  </div>
                ))}
              </div>
            )}
          </section>
        </div>
      )}

      {activeTab === "overview" && (
        <div role="tabpanel" id="admin-panel-overview" aria-labelledby="admin-tab-overview" className="space-y-6">

      {error && (
        <div role="alert" className="p-3.5 rounded-[14px] bg-[var(--status-danger-soft)] text-[var(--status-danger)] text-xs font-medium">
          {error}
        </div>
      )}

      {metrics && (
        <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
          <div className="apple-card min-w-0 rounded-[20px] p-4">
            <div className="text-xs text-[var(--ink-secondary)]">Total revenue</div>
            <div className="num-slashed text-base font-bold leading-tight text-[var(--ink-primary)] mt-1 sm:text-2xl">
              <AnimatedNumber value={Number(metrics.totalRevenueInr)} decimals={2} prefix="₹" className="num-slashed" />
            </div>
          </div>
          <div className="apple-card min-w-0 rounded-[20px] p-4">
            <div className="text-xs text-[var(--ink-secondary)]">Active / Delivered</div>
            <div className="num-slashed text-base font-bold leading-tight text-[var(--ink-primary)] mt-1 sm:text-2xl">
              <AnimatedNumber value={metrics.activeOrders} className="num-slashed" /> / <AnimatedNumber value={metrics.deliveredOrders} className="num-slashed" />
            </div>
          </div>
          <div className="apple-card min-w-0 rounded-[20px] p-4">
            <div className="text-xs text-[var(--ink-secondary)]">Available riders</div>
            <div className="num-slashed text-base font-bold leading-tight text-[var(--ink-primary)] mt-1 sm:text-2xl">
              <AnimatedNumber value={metrics.availableRiders} className="num-slashed" />
            </div>
          </div>
          <div className="apple-card min-w-0 rounded-[20px] p-4">
            <div className="text-xs text-[var(--ink-secondary)]">Low stock / Open POs</div>
            <div className="num-slashed text-base font-bold leading-tight text-[var(--ink-primary)] mt-1 sm:text-2xl">
              <AnimatedNumber value={metrics.lowStockSkus} className="num-slashed" /> / <AnimatedNumber value={metrics.openPurchaseOrders} className="num-slashed" />
            </div>
          </div>
        </div>
      )}

      {opsMetrics && (
        <section className="apple-card rounded-[20px] p-5 space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="text-sm font-bold text-[var(--ink-primary)]">Ops Metrics</h2>
              <p className="text-xs text-[var(--ink-secondary)] mt-0.5">
                Live operational signals from Prometheus / Micrometer. Scraped internally at <code>/actuator/prometheus</code> (ADMIN only).
              </p>
            </div>
            <span className="num-slashed text-[11px] text-[var(--ink-muted)]">
              Updated {new Date(opsMetrics.capturedAt).toLocaleTimeString()}
            </span>
          </div>
          <div className="grid grid-cols-2 sm:grid-cols-3 xl:grid-cols-4 gap-2.5">
            <OpsTile
              label="Held reservations"
              value={<AnimatedNumber value={opsMetrics.heldReservations} className="num-slashed" />}
              hint="Active checkout locks"
            />
            <OpsTile
              label="Quarantined expired batches"
              value={<AnimatedNumber value={opsMetrics.quarantinedExpiredBatches} className="num-slashed" />}
              hint="Expired before today"
            />
            <OpsTile
              label="Out-of-stock SKUs"
              value={<AnimatedNumber value={opsMetrics.outOfStockSkus} className="num-slashed" />}
              hint="Active catalog SKUs"
            />
            <OpsTile
              label="Open POs"
              value={<AnimatedNumber value={opsMetrics.openPurchaseOrders} className="num-slashed" />}
              hint={`Value ₹${Number(opsMetrics.openPurchaseOrderValueInr).toFixed(0)}`}
            />
            <OpsTile
              label="Webhook failures"
              value={<AnimatedNumber value={opsMetrics.paymentWebhookFailures} className="num-slashed" />}
              hint="Rejected / failed deliveries"
            />
            <OpsTile
              label="Refund failures"
              value={<AnimatedNumber value={opsMetrics.refundFailures} className="num-slashed" />}
              hint="Razorpay dispatch failures"
            />
            <OpsTile
              label="AI support escalations"
              value={<AnimatedNumber value={opsMetrics.aiSupportEscalations} className="num-slashed" />}
              hint="Escalated to queue"
            />
            <OpsTile
              label="AI chat latency"
              value={
                <span>
                  <AnimatedNumber value={opsMetrics.aiChatAvgLatencyMs} decimals={0} suffix=" ms" className="num-slashed" />
                </span>
              }
              hint={`${opsMetrics.aiChatCount} turns • max ${opsMetrics.aiChatMaxLatencyMs.toFixed(0)} ms`}
            />
            <OpsTile
              label="Dish-to-Cart latency"
              value={<AnimatedNumber value={opsMetrics.dishToCartAvgLatencyMs} decimals={0} suffix=" ms" className="num-slashed" />}
              hint={`${opsMetrics.dishToCartCount} plans • max ${opsMetrics.dishToCartMaxLatencyMs.toFixed(0)} ms`}
            />
          </div>
        </section>
      )}

      <div className="grid lg:grid-cols-2 gap-5">
        <section className="apple-card rounded-[20px] p-5 space-y-3">
          <h2 className="text-sm font-bold text-[var(--ink-primary)]">Dark store operations</h2>
          <div className="divide-y apple-hairline">
            {stores.map((st) => {
              const currentSurge = Number(st.surgeFee ?? 0);
              const draft = surgeDraft[st.id] ?? String(currentSurge);
              return (
                <div key={st.id} className="py-3 flex flex-wrap items-center justify-between gap-3 text-xs">
                  <div className="min-w-0">
                    <div className="num-slashed font-semibold text-[var(--ink-primary)] break-words">#{st.id} {st.name}</div>
                    <div className="num-slashed text-[var(--ink-secondary)]">
                      {st.open !== false ? "Open" : "Closed"} • Surge ₹{currentSurge}
                    </div>
                  </div>
                  <div className="flex flex-wrap items-center gap-2">
                    <button
                      type="button"
                      onClick={() => void updateStoreOps(st, st.open === false, currentSurge)}
                      className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full bg-[var(--surface-3)] px-4 text-[var(--ink-primary)] font-semibold cursor-pointer"
                    >
                      {st.open !== false ? "Close" : "Open"}
                    </button>
                    <input
                      type="number"
                      min="0"
                      value={draft}
                      aria-label={`Surge fee for ${st.name}`}
                      onChange={(e) => setSurgeDraft({ ...surgeDraft, [st.id]: e.target.value })}
                      className="input-field w-20 h-11 shrink-0 px-2 rounded-[8px] num-slashed"
                    />
                    <button
                      type="button"
                      onClick={() => void updateStoreOps(st, st.open !== false, Number(draft) || 0)}
                      className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full apple-btn-primary px-4 font-semibold cursor-pointer"
                    >
                      Set surge
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        </section>
        
        <section className="apple-card rounded-[20px] p-5 space-y-3">
          <h2 className="text-sm font-bold text-[var(--ink-primary)]">Coupons</h2>
          <form
            onSubmit={async (e) => {
              e.preventDefault();
              try {
                await apiFetch("/coupons", {
                  method: "POST",
                  body: JSON.stringify({
                    code: newCoupon.code,
                    title: newCoupon.title,
                    discountType: newCoupon.discountType,
                    discountValue: Number(newCoupon.discountValue),
                    minOrderAmount: Number(newCoupon.minOrderAmount),
                    active: true,
                  }),
                });
                setNewCoupon({ code: "", title: "", discountType: "FLAT", discountValue: "50", minOrderAmount: "199" });
                showToast("Coupon created");
                await refreshAll();
              } catch (err: unknown) {
                setError(getErrorMessage(err));
              }
            }}
            className="grid grid-cols-2 sm:grid-cols-5 gap-2 text-xs"
          >
            <input
              required
              placeholder="CODE"
              value={newCoupon.code}
              onChange={(e) => setNewCoupon({ ...newCoupon, code: e.target.value.toUpperCase() })}
              className="input-field h-11 px-2.5 rounded-[8px] font-mono num-slashed uppercase"
            />
            <input
              required
              placeholder="Title"
              value={newCoupon.title}
              onChange={(e) => setNewCoupon({ ...newCoupon, title: e.target.value })}
              className="input-field h-11 px-2.5 rounded-[8px]"
            />
            <select
              value={newCoupon.discountType}
              onChange={(e) => setNewCoupon({ ...newCoupon, discountType: e.target.value as "FLAT" | "PERCENT" })}
              className="input-field h-11 px-2 rounded-[8px]"
            >
              <option value="FLAT">FLAT ₹</option>
              <option value="PERCENT">PERCENT %</option>
            </select>
            <input
              required
              type="number"
              value={newCoupon.discountValue}
              aria-label="Discount value"
              onChange={(e) => setNewCoupon({ ...newCoupon, discountValue: e.target.value })}
              className="input-field h-11 px-2.5 rounded-[8px] num-slashed"
            />
            <button type="submit" className="btn-tactile col-span-2 h-11 rounded-full apple-btn-primary font-semibold cursor-pointer sm:col-span-1">
              Add
            </button>
          </form>

          <div className="divide-y apple-hairline max-h-44 overflow-y-auto text-xs">
            {coupons.map((cp) => (
              <div key={cp.id} className="py-2 flex items-center justify-between gap-2">
                <span className="min-w-0 break-words">
                  <strong className="font-mono num-slashed">{cp.code}</strong> — {cp.title}
                </span>
                <span className="num-slashed shrink-0 whitespace-nowrap text-[var(--ink-secondary)]">
                  {cp.discountType === "FLAT" ? `₹${cp.discountValue}` : `${cp.discountValue}%`} off
                </span>
              </div>
            ))}
          </div>
        </section>
      </div>

      <section className="apple-card rounded-[20px] p-5 space-y-3">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="min-w-0">
            <h2 className="text-sm font-bold text-[var(--ink-primary)]">
              Bulk Catalog Import
            </h2>
            <p className="text-xs text-[var(--ink-secondary)]">
              Paste 1–500 SKU records JSON. Set <code>dataSource</code> to <code>OPEN_FOOD_FACTS</code> or <code>ADMIN_IMPORT</code> to keep provenance explicit.
            </p>
          </div>
          <button
            type="button"
            disabled={importing || !importJson.trim()}
            onClick={() => void handleBulkImport()}
            className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full apple-btn-primary px-4 text-xs font-semibold cursor-pointer disabled:opacity-50"
          >
            {importing ? "Importing..." : "Import SKUs"}
          </button>
        </div>
        <textarea
          rows={5}
          value={importJson}
          onChange={(e) => setImportJson(e.target.value)}
          placeholder='[{"sku":"OFF-001","name":"Tata Salt 1 kg","brand":"Tata","category":"Masala, Oil & More","mrp":30,"sellingPrice":28,"dataSource":"OPEN_FOOD_FACTS","storeId":1,"initialStock":40}]'
          className="input-field w-full p-3 rounded-[12px] text-xs font-mono"
        />
        {importSummary && (
          <p className="text-xs font-medium text-[var(--accent-text-safe)]">{importSummary}</p>
        )}
      </section>
        </div>
      )}
    </main>
  );
}

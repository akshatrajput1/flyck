import { useCallback, useEffect, useState } from "react";
import { PackageCheck, Truck, CheckCircle2, XCircle, Plus, RefreshCw, Clock } from "lucide-react";
import {
  applyClearanceMarkdown,
  approvePo,
  cancelPo,
  createManualPo,
  fetchExpiringSoonBatches,
  fetchPurchaseOrders,
  fetchReplenishmentKpis,
  fetchSuppliers,
  markPoInTransit,
  receivePoGrn,
  type ExpiringBatchDto,
  type PoStatus,
  type PurchaseOrderDto,
  type ReplenishmentKpis,
  type SupplierDto,
} from "../../api/replenishment";
import { getErrorMessage } from "../../api/client";
import { useStompTopic } from "../../hooks/useStompTopic";
import { useToast } from "../Toast";
import AnimatedNumber from "../ui/AnimatedNumber";
import GenieDialog from "../../motion/GenieDialog";

const STATUS_FILTERS: Array<{ label: string; value: PoStatus | "ALL" }> = [
  { label: "All", value: "ALL" },
  { label: "Auto-created", value: "AUTO_CREATED" },
  { label: "Approved", value: "APPROVED" },
  { label: "In transit", value: "IN_TRANSIT" },
  { label: "Partial", value: "PARTIALLY_RECEIVED" },
  { label: "Received", value: "RECEIVED" },
  { label: "Cancelled", value: "CANCELLED" },
];

const STATUS_STYLE: Record<PoStatus, string> = {
  AUTO_CREATED: "bg-[var(--accent)] text-[var(--accent-ink)]",
  APPROVED: "bg-[var(--surface-3)] text-[var(--ink-primary)] border border-[var(--border-subtle)]",
  IN_TRANSIT: "bg-[var(--accent-soft)] text-[var(--ink-primary)] border border-[var(--accent-border-safe)]",
  PARTIALLY_RECEIVED: "bg-[var(--surface-3)] text-[var(--ink-primary)] border border-[var(--border-strong)]",
  RECEIVED: "bg-[var(--surface-3)] text-[var(--ink-secondary)]",
  CANCELLED: "bg-[var(--status-danger-soft)] text-[var(--status-danger)]",
};

function formatEta(iso?: string | null) {
  if (!iso) return "—";
  const diffMin = Math.round((new Date(iso).getTime() - Date.now()) / 60000);
  if (Number.isNaN(diffMin)) return "—";
  if (diffMin <= 0) return "Due now";
  if (diffMin < 60) return `~${diffMin} min`;
  return `~${Math.round(diffMin / 60)} hr`;
}

function defaultExpiryDate(days = 14) {
  const d = new Date(Date.now() + days * 86400000);
  return d.toISOString().slice(0, 10);
}

const CLEARANCE_OPTIONS = [10, 20, 30, 40, 50];

function formatInr(value?: number | string | null) {
  if (value === null || value === undefined) return "—";
  const n = Number(value);
  if (!Number.isFinite(n)) return "—";
  return `₹${n.toFixed(Number.isInteger(n) ? 0 : 2)}`;
}

export default function ReplenishmentPanel() {
  const { showToast } = useToast();
  const [statusFilter, setStatusFilter] = useState<PoStatus | "ALL">("ALL");
  const [kpis, setKpis] = useState<ReplenishmentKpis | null>(null);
  const [pos, setPos] = useState<PurchaseOrderDto[]>([]);
  const [suppliers, setSuppliers] = useState<SupplierDto[]>([]);
  const [expiringSoon, setExpiringSoon] = useState<ExpiringBatchDto[]>([]);
  const [showAllExpiring, setShowAllExpiring] = useState(false);
  const [busyBatch, setBusyBatch] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [busyPo, setBusyPo] = useState<string | null>(null);
  const [error, setError] = useState("");

  const [grnTarget, setGrnTarget] = useState<PurchaseOrderDto | null>(null);
  const [grnQty, setGrnQty] = useState("");
  const [grnExpiry, setGrnExpiry] = useState(defaultExpiryDate(14));
  const [grnCost, setGrnCost] = useState("");

  const [showCreate, setShowCreate] = useState(false);
  const [createDraft, setCreateDraft] = useState({
    storeId: "1",
    sku: "",
    supplierId: "",
    orderedQuantity: "30",
    etaMinutes: "30",
  });

  const refresh = useCallback(async () => {
    try {
      const [k, page, sup, exp] = await Promise.all([
        fetchReplenishmentKpis(),
        fetchPurchaseOrders({ status: statusFilter, size: 40 }),
        fetchSuppliers(),
        fetchExpiringSoonBatches(),
      ]);
      setKpis(k);
      setPos(page.content);
      setSuppliers(sup);
      setExpiringSoon(exp);
      setError("");
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setLoading(false);
    }
  }, [statusFilter]);

  useEffect(() => {
    void refresh();
  }, [refresh]);

  useStompTopic("/topic/admin/replenishment", () => {
    void refresh();
  });

  const applyMarkdown = async (batchId: number, pct: number) => {
    setBusyBatch(batchId);
    setError("");
    try {
      await applyClearanceMarkdown(batchId, pct);
      showToast(`Clearance ${pct}% applied`);
      await refresh();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusyBatch(null);
    }
  };

  const runAction = async (poNumber: string, fn: () => Promise<unknown>, successMsg: string) => {
    setBusyPo(poNumber);
    setError("");
    try {
      await fn();
      showToast(successMsg);
      await refresh();
      return true;
    } catch (err: unknown) {
      setError(getErrorMessage(err));
      return false;
    } finally {
      setBusyPo(null);
    }
  };

  const openGrnModal = (po: PurchaseOrderDto) => {
    setGrnTarget(po);
    setGrnQty(String(Math.max(1, po.remainingQty)));
    setGrnExpiry(defaultExpiryDate(14));
    setGrnCost(po.unitCost > 0 ? String(po.unitCost) : "");
  };

  const submitGrn = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!grnTarget) return;
    const qty = Number(grnQty);
    if (!Number.isFinite(qty) || qty <= 0) {
      setError("Enter a valid received quantity.");
      return;
    }
    const ok = await runAction(
      grnTarget.poNumber,
      () =>
        receivePoGrn(grnTarget.poNumber, {
          receivedQty: qty,
          expiryDate: grnExpiry,
          unitCost: grnCost ? Number(grnCost) : undefined,
        }),
      `GRN recorded for ${grnTarget.poNumber} (+${qty} units)`,
    );
    if (ok) setGrnTarget(null);
  };

  const submitCreatePo = async (e: React.FormEvent) => {
    e.preventDefault();
    setError("");
    try {
      await createManualPo({
        storeId: Number(createDraft.storeId) || 1,
        sku: createDraft.sku.trim(),
        supplierId: createDraft.supplierId ? Number(createDraft.supplierId) : undefined,
        orderedQuantity: Number(createDraft.orderedQuantity) || 30,
        etaMinutes: Number(createDraft.etaMinutes) || 30,
      });
      showToast("Manual purchase order created");
      setShowCreate(false);
      setCreateDraft({ storeId: "1", sku: "", supplierId: "", orderedQuantity: "30", etaMinutes: "30" });
      await refresh();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  };

  return (
    <div className="space-y-5">
      {error && (
        <div role="alert" className="p-3.5 rounded-[14px] bg-[var(--status-danger-soft)] text-[var(--status-danger)] text-xs font-medium">
          {error}
        </div>
      )}

      {kpis && (
        <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
          <div className="apple-card min-w-0 rounded-[20px] p-4">
            <div className="text-xs text-[var(--ink-secondary)]">Stockout SKUs</div>
            <div className="num-slashed text-xl font-bold text-[var(--ink-primary)] mt-1 sm:text-2xl">
              <AnimatedNumber value={kpis.stockoutSkus} className="num-slashed" />
            </div>
          </div>
          <div className="apple-card min-w-0 rounded-[20px] p-4">
            <div className="text-xs text-[var(--ink-secondary)]">Open POs</div>
            <div className="num-slashed text-xl font-bold text-[var(--ink-primary)] mt-1 sm:text-2xl">
              <AnimatedNumber value={kpis.openPoCount} className="num-slashed" />
            </div>
          </div>
          <div className="apple-card min-w-0 rounded-[20px] p-4">
            <div className="text-xs text-[var(--ink-secondary)]">In-transit value</div>
            <div className="num-slashed text-xl font-bold leading-tight text-[var(--ink-primary)] mt-1 sm:text-2xl">
              <AnimatedNumber value={Number(kpis.inTransitValueInr)} decimals={0} prefix="₹" className="num-slashed" />
            </div>
          </div>
          <div className="apple-card min-w-0 rounded-[20px] p-4">
            <div className="text-xs text-[var(--ink-secondary)]">Avg fill rate</div>
            <div className="num-slashed text-xl font-bold text-[var(--ink-primary)] mt-1 sm:text-2xl">
              <AnimatedNumber value={kpis.avgFillRatePercent} decimals={1} suffix="%" className="num-slashed" />
            </div>
          </div>
        </div>
      )}

      <section className="apple-card rounded-[20px] p-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-sm font-bold text-[var(--ink-primary)] inline-flex items-center gap-1.5">
              <Clock className="w-4 h-4 text-[var(--accent-text-safe)]" />
              Expiring Soon — Clearance Markdown
            </h2>
            <p className="text-xs text-[var(--ink-secondary)] mt-0.5">
              Active batches expiring in the next 24–48 hours. Expired batches stay quarantined and never appear here.
            </p>
          </div>
        </div>

        {expiringSoon.length === 0 ? (
          <div className="py-6 text-center text-xs text-[var(--ink-secondary)]">
            No batches expiring in the next 48 hours.
          </div>
        ) : (
          <>
          <div className="divide-y apple-hairline">
            {(showAllExpiring ? expiringSoon : expiringSoon.slice(0, 12)).map((b) => {
              const busy = busyBatch === b.batchId;
              return (
                <div key={b.batchId} className="py-3.5 flex flex-col lg:flex-row lg:items-center justify-between gap-3 text-xs">
                  <div className="space-y-1 min-w-0">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-medium text-[var(--ink-primary)] break-words">{b.productName}</span>
                      <span className="num-slashed font-mono text-[11px] text-[var(--ink-muted)]">{b.sku}</span>
                      <span className="px-2 py-0.5 rounded-full text-[10px] font-bold bg-[var(--accent-soft)] text-[var(--ink-primary)] border border-[var(--accent-border-safe)]">
                        {b.freshnessLabel}
                      </span>
                      {b.clearanceDiscountPct && (
                        <span className="num-slashed px-2 py-0.5 rounded-full text-[10px] font-bold bg-[var(--accent)] text-[var(--accent-ink)]">
                          -{b.clearanceDiscountPct}% CLEARANCE
                        </span>
                      )}
                    </div>
                    <div className="num-slashed text-[var(--ink-secondary)] break-words">
                      Batch {b.batchCode} • Exp {b.expiryDate} • Qty {b.availableQuantity} • Store #{b.storeId}
                    </div>
                    <div className="num-slashed text-[var(--ink-secondary)]">
                      Price {formatInr(b.sellingPrice)}
                      {b.clearancePrice != null && (
                        <span className="ml-1.5 font-semibold text-[var(--ink-primary)]">
                          → {formatInr(b.clearancePrice)}
                        </span>
                      )}
                    </div>
                  </div>
                  <div className="flex flex-wrap items-center gap-1.5 shrink-0">
                    {CLEARANCE_OPTIONS.map((pct) => {
                      const active = b.clearanceDiscountPct === pct;
                      return (
                        <button
                          key={pct}
                          type="button"
                          disabled={busy}
                          onClick={() => void applyMarkdown(b.batchId, pct)}
                          className={`btn-tactile h-11 min-w-[44px] shrink-0 whitespace-nowrap px-3 rounded-full num-slashed font-semibold cursor-pointer disabled:opacity-50 ${
                            active
                              ? "bg-[var(--accent)] text-[var(--accent-ink)] border border-[var(--accent)]"
                              : "bg-[var(--surface-3)] text-[var(--ink-primary)] border apple-hairline"
                          }`}
                        >
                          -{pct}%
                        </button>
                      );
                    })}
                  </div>
                </div>
              );
            })}
          </div>
          {expiringSoon.length > 12 && (
            <div className="pt-2 flex justify-center">
              <button
                type="button"
                onClick={() => setShowAllExpiring((v) => !v)}
                className="btn-tactile h-11 px-4 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] border apple-hairline text-xs font-semibold cursor-pointer num-slashed"
              >
                {showAllExpiring
                  ? "Show fewer batches"
                  : `Show all ${expiringSoon.length} expiring batches`}
              </button>
            </div>
          )}
          </>
        )}
      </section>

      <section className="apple-card rounded-[20px] p-5 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-sm font-bold text-[var(--ink-primary)]">
              Purchase Orders &amp; Vendor GRN
            </h2>
            <p className="text-xs text-[var(--ink-secondary)] mt-0.5">
              Closed-loop replenishment: low stock auto-triggers POs; receiving GRN creates fresh FEFO batches.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() => void refresh()}
              className="btn-tactile h-11 shrink-0 whitespace-nowrap px-4 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer"
            >
              <RefreshCw className="w-3.5 h-3.5" /> Refresh
            </button>
            <button
              type="button"
              onClick={() => setShowCreate((v) => !v)}
              className="btn-tactile h-11 shrink-0 whitespace-nowrap px-4 rounded-full apple-btn-primary text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer"
            >
              <Plus className="w-3.5 h-3.5" /> New PO
            </button>
          </div>
        </div>

        {showCreate && (
          <form onSubmit={submitCreatePo} className="p-4 rounded-[14px] bg-[var(--surface-2)] border apple-hairline grid grid-cols-1 sm:grid-cols-5 gap-2.5 text-xs">
            <input
              required
              type="number"
              min="1"
              placeholder="Store ID"
              value={createDraft.storeId}
              onChange={(e) => setCreateDraft({ ...createDraft, storeId: e.target.value })}
              className="input-field h-11 px-2.5 rounded-[8px] num-slashed"
            />
            <input
              required
              placeholder="SKU (e.g. FLY-01-...)"
              value={createDraft.sku}
              onChange={(e) => setCreateDraft({ ...createDraft, sku: e.target.value })}
              className="input-field h-11 px-2.5 rounded-[8px] font-mono num-slashed"
            />
            <select
              value={createDraft.supplierId}
              onChange={(e) => setCreateDraft({ ...createDraft, supplierId: e.target.value })}
              className="input-field h-11 px-2 rounded-[8px]"
            >
              <option value="">Auto supplier</option>
              {suppliers.map((s) => (
                <option key={s.id} value={s.id}>{s.name}</option>
              ))}
            </select>
            <input
              required
              type="number"
              min="1"
              placeholder="Qty"
              value={createDraft.orderedQuantity}
              onChange={(e) => setCreateDraft({ ...createDraft, orderedQuantity: e.target.value })}
              className="input-field h-11 px-2.5 rounded-[8px] num-slashed"
            />
            <button type="submit" className="btn-tactile h-11 rounded-full apple-btn-primary font-semibold cursor-pointer">
              Create PO
            </button>
          </form>
        )}

        <div className="flex flex-wrap gap-2">
          {STATUS_FILTERS.map((f) => {
            const active = statusFilter === f.value;
            return (
              <button
                key={f.value}
                type="button"
                onClick={() => setStatusFilter(f.value)}
                className={`btn-tactile h-11 shrink-0 whitespace-nowrap px-4 rounded-full text-xs font-semibold cursor-pointer ${
                  active
                    ? "bg-[var(--accent)] text-[var(--accent-ink)]"
                    : "bg-[var(--surface-3)] text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                }`}
              >
                {f.label}
              </button>
            );
          })}
        </div>

        {loading ? (
          <div className="space-y-2">
            {Array.from({ length: 3 }).map((_, i) => (
              <div key={i} className="flyck-skeleton h-16 rounded-[12px]" />
            ))}
          </div>
        ) : pos.length === 0 ? (
          <div className="py-10 text-center text-xs text-[var(--ink-secondary)]">
            No purchase orders in this filter.
          </div>
        ) : (
          <div className="divide-y apple-hairline">
            {pos.map((po) => {
              const isOpen =
                po.status === "AUTO_CREATED" ||
                po.status === "APPROVED" ||
                po.status === "IN_TRANSIT" ||
                po.status === "PARTIALLY_RECEIVED";
              const busy = busyPo === po.poNumber;

              return (
                <div key={po.poNumber} className="py-3.5 flex flex-col lg:flex-row lg:items-center justify-between gap-3 text-xs">
                  <div className="space-y-1 min-w-0">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="num-slashed font-mono font-bold text-[var(--ink-primary)]">{po.poNumber}</span>
                      <span className={`px-2 py-0.5 rounded-full text-[10px] font-bold ${STATUS_STYLE[po.status]}`}>
                        {po.status.replaceAll("_", " ")}
                      </span>
                      <span className="text-[11px] text-[var(--ink-muted)]">
                        Trigger: {po.triggerReason.replaceAll("_", " ")}
                      </span>
                    </div>
                    <div className="text-[var(--ink-primary)] font-medium break-words">
                      {po.productName} <span className="num-slashed text-[var(--ink-muted)] font-mono">({po.sku})</span>
                    </div>
                    <div className="num-slashed text-[var(--ink-secondary)] break-words">
                      Store #{po.storeId} • {po.supplierName} • Received {po.receivedQty}/{po.orderedQuantity} • ETA {formatEta(po.expectedEta)}
                      {po.unitCost > 0 ? ` • ₹${Number(po.lineValue).toFixed(0)}` : ""}
                    </div>
                  </div>

                  {isOpen && (
                    <div className="flex flex-wrap items-center gap-2 shrink-0">
                      {po.status === "AUTO_CREATED" && (
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void runAction(po.poNumber, () => approvePo(po.poNumber), `Approved ${po.poNumber}`)}
                          className="btn-tactile h-11 shrink-0 whitespace-nowrap px-4 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                        >
                          <CheckCircle2 className="w-3.5 h-3.5" /> Approve
                        </button>
                      )}
                      {(po.status === "AUTO_CREATED" || po.status === "APPROVED") && (
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void runAction(po.poNumber, () => markPoInTransit(po.poNumber, 25), `${po.poNumber} marked in transit`)}
                          className="btn-tactile h-11 shrink-0 whitespace-nowrap px-4 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                        >
                          <Truck className="w-3.5 h-3.5" /> In transit
                        </button>
                      )}
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => openGrnModal(po)}
                        className="btn-tactile h-11 shrink-0 whitespace-nowrap px-4 rounded-full apple-btn-primary font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                      >
                        <PackageCheck className="w-3.5 h-3.5" /> Receive GRN
                      </button>
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => void runAction(po.poNumber, () => cancelPo(po.poNumber), `Cancelled ${po.poNumber}`)}
                        className="btn-tactile h-11 shrink-0 whitespace-nowrap px-4 rounded-full text-[var(--status-danger)] hover:bg-[var(--status-danger-soft)] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                      >
                        <XCircle className="w-3.5 h-3.5" /> Cancel
                      </button>
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </section>

      <GenieDialog
        open={grnTarget !== null}
        onClose={() => setGrnTarget(null)}
        label={grnTarget ? `Receive GRN for ${grnTarget.poNumber}` : "Receive GRN"}
        className="w-[min(28rem,calc(100vw-2rem))]"
      >
        {grnTarget && (
          <form
            onSubmit={submitGrn}
            className="apple-sheet-glass border rounded-[20px] p-5 w-full space-y-4 text-xs"
          >
            <div>
              <h3 className="num-slashed text-base font-bold text-[var(--ink-primary)] break-words">
                Receive GRN — {grnTarget.poNumber}
              </h3>
              <p className="num-slashed text-[var(--ink-secondary)] mt-0.5 break-words">
                {grnTarget.productName} ({grnTarget.receivedQty}/{grnTarget.orderedQuantity} already received)
              </p>
            </div>
            <label className="block space-y-1">
              <span className="font-semibold text-[var(--ink-secondary)]">Received quantity</span>
              <input
                required
                type="number"
                min="1"
                value={grnQty}
                onChange={(e) => setGrnQty(e.target.value)}
                className="input-field w-full h-11 px-3 rounded-[10px] num-slashed"
              />
            </label>
            <label className="block space-y-1">
              <span className="font-semibold text-[var(--ink-secondary)]">Fresh batch expiry date</span>
              <input
                required
                type="date"
                value={grnExpiry}
                onChange={(e) => setGrnExpiry(e.target.value)}
                className="input-field w-full h-11 px-3 rounded-[10px] num-slashed"
              />
            </label>
            <label className="block space-y-1">
              <span className="font-semibold text-[var(--ink-secondary)]">Unit cost (₹, optional)</span>
              <input
                type="number"
                step="0.01"
                min="0"
                value={grnCost}
                onChange={(e) => setGrnCost(e.target.value)}
                className="input-field w-full h-11 px-3 rounded-[10px] num-slashed"
              />
            </label>
            <div className="flex justify-end gap-2 pt-2">
              <button
                type="button"
                onClick={() => setGrnTarget(null)}
                className="btn-tactile h-11 px-4 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] font-semibold cursor-pointer"
              >
                Close
              </button>
              <button
                type="submit"
                disabled={busyPo === grnTarget.poNumber}
                className="btn-tactile h-11 px-5 rounded-full apple-btn-primary font-semibold cursor-pointer disabled:opacity-50"
              >
                Confirm GRN
              </button>
            </div>
          </form>
        )}
      </GenieDialog>
    </div>
  );
}

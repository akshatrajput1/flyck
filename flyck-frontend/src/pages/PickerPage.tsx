import { useEffect, useState, useCallback, useRef } from "react";
import {
  Play,
  CheckCircle2,
  Clock,
  RefreshCw,
  ArrowLeftRight,
  Ban,
  Camera,
  ScanBarcode,
  Loader2,
} from "lucide-react";
import { apiFetch, getErrorMessage } from "../api/client";
import { uploadMediaViaPresignedPut } from "../api/media";
import { useAuth } from "../context/AuthContext";
import { useStompTopic } from "../hooks/useStompTopic";
import { useToast } from "../components/Toast";
import type {
  Order,
  PickerManifest,
  PickerManifestItem,
  PickerProfile,
} from "../types/flyck";

function SlaBadge({ slaDeadline }: { slaDeadline: string }) {
  const [secondsLeft, setSecondsLeft] = useState(() =>
    Math.floor((new Date(slaDeadline).getTime() - Date.now()) / 1000),
  );
  useEffect(() => {
    const id = window.setInterval(() => {
      setSecondsLeft(Math.floor((new Date(slaDeadline).getTime() - Date.now()) / 1000));
    }, 1000);
    return () => window.clearInterval(id);
  }, [slaDeadline]);

  const overdue = secondsLeft < 0;
  const abs = Math.abs(secondsLeft);
  const mins = Math.floor(abs / 60);
  const secs = String(abs % 60).padStart(2, "0");

  return (
    <span
      className={`inline-flex shrink-0 items-center gap-1 px-2.5 py-1 rounded-full text-xs font-mono font-semibold num-slashed ${
        overdue
          ? "bg-[var(--status-danger-soft)] text-[var(--status-danger)]"
          : secondsLeft < 180
            ? "bg-[var(--status-warn-soft)] text-[var(--status-warn)]"
            : "bg-[var(--accent-soft)] text-[var(--accent-text-safe)]"
      }`}
    >
      <Clock className="w-3 h-3" />
      {overdue ? "Overdue" : `${mins}:${secs}`}
    </span>
  );
}

export default function PickerPage() {
  const { auth } = useAuth();
  const { showToast } = useToast();
  const [profile, setProfile] = useState<PickerProfile | null>(null);
  const [queue, setQueue] = useState<Order[]>([]);
  const [activeManifest, setActiveManifest] = useState<PickerManifest | null>(null);
  const [subTarget, setSubTarget] = useState<PickerManifestItem | null>(null);
  const [batchDraft, setBatchDraft] = useState<Record<number, string>>({});
  const [bagPhotoByOrder, setBagPhotoByOrder] = useState<
    Record<string, { key: string; url: string }>
  >({});
  const [uploadingPhoto, setUploadingPhoto] = useState(false);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const bagInputRef = useRef<HTMLInputElement | null>(null);

  const loadManifest = useCallback(async (orderRef: string) => {
    const manifest = await apiFetch<PickerManifest>(`/picker/orders/${orderRef}/manifest`);
    setActiveManifest(manifest);
  }, []);

  const refreshQueue = useCallback(async () => {
    try {
      const [prof, orders] = await Promise.all([
        apiFetch<PickerProfile>("/picker/profile"),
        apiFetch<Order[]>("/picker/orders"),
      ]);
      setProfile(prof);
      setQueue(orders);
      if (orders.length > 0) {
        const currentRef =
          activeManifest && orders.some((o) => o.orderReference === activeManifest.orderReference)
            ? activeManifest.orderReference
            : orders[0].orderReference;
        await loadManifest(currentRef);
      } else {
        setActiveManifest(null);
      }
      setError("");
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  }, [activeManifest, loadManifest]);

  useEffect(() => {
    let active = true;
    Promise.all([
      apiFetch<PickerProfile>("/picker/profile"),
      apiFetch<Order[]>("/picker/orders"),
    ])
      .then(async ([prof, orders]) => {
        if (!active) return;
        setProfile(prof);
        setQueue(orders);
        if (orders.length > 0) {
          const manifest = await apiFetch<PickerManifest>(
            `/picker/orders/${orders[0].orderReference}/manifest`,
          );
          if (active) setActiveManifest(manifest);
        } else {
          setActiveManifest(null);
        }
        setError("");
      })
      .catch((err: unknown) => {
        if (active) setError(getErrorMessage(err));
      });
    return () => {
      active = false;
    };
  }, []);

  const storeId = profile?.assignedStoreId ?? auth?.assignedStoreId ?? null;
  useStompTopic<unknown>(storeId ? `/topic/stores/${storeId}/orders` : null, () => {
    void refreshQueue();
  });

  const handleUploadPackedBagPhoto = async (
    orderRef: string,
    fileOrBlob: Blob,
    filename: string,
    contentType: string,
  ) => {
    setUploadingPhoto(true);
    setError("");
    try {
      const uploaded = await uploadMediaViaPresignedPut("packed-bags", fileOrBlob, filename, contentType);
      setBagPhotoByOrder((prev) => ({
        ...prev,
        [orderRef]: { key: uploaded.objectKey, url: uploaded.publicUrl },
      }));
      showToast("Packed-bag photo uploaded");
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setUploadingPhoto(false);
    }
  };

  const captureQuickBagProof = (orderRef: string) => {
    const canvas = document.createElement("canvas");
    canvas.width = 640;
    canvas.height = 400;
    const ctx = canvas.getContext("2d");
    if (ctx) {
      ctx.fillStyle = "#141416";
      ctx.fillRect(0, 0, 640, 400);
      ctx.fillStyle = "#f5f5f7";
      ctx.font = "bold 20px sans-serif";
      ctx.fillText(`Sealed Bag Proof • ${orderRef}`, 40, 80);
      ctx.fillStyle = "#a1a1a6";
      ctx.font = "15px monospace";
      ctx.fillText(`Store #${storeId ?? 1} • ${new Date().toLocaleString()}`, 40, 120);
    }
    canvas.toBlob(
      (blob) => {
        if (blob) void handleUploadPackedBagPhoto(orderRef, blob, `packed-${orderRef}.jpg`, "image/jpeg");
      },
      "image/jpeg",
      0.9,
    );
  };

  const activePhoto = activeManifest ? bagPhotoByOrder[activeManifest.orderReference] : undefined;

  return (
    <main className="max-w-[1440px] mx-auto px-3 sm:px-6 py-6 space-y-5">
      <div className="apple-card rounded-[20px] p-5 flex flex-wrap items-center justify-between gap-4">
        <div className="min-w-0">
          <p className="num-slashed text-xs font-semibold uppercase tracking-wider text-[var(--accent-text-safe)]">
            Dark Store #{storeId ?? "—"}
          </p>
          <h1 className="font-display text-2xl font-bold text-[var(--ink-primary)]">
            Picking Console
          </h1>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => void refreshQueue()}
            aria-label="Refresh picking queue"
            className="btn-tactile h-11 w-11 shrink-0 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
          >
            <RefreshCw className="w-4 h-4" />
          </button>
          <button
            type="button"
            disabled={busy || !profile}
            onClick={async () => {
              if (!profile) return;
              setBusy(true);
              try {
                const updated = await apiFetch<PickerProfile>(`/picker/shift?onShift=${!profile.onShift}`, { method: "POST" });
                setProfile(updated);
                showToast(updated.onShift ? "Shift started" : "Shift ended", "info");
              } finally {
                setBusy(false);
              }
            }}
            className={`btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full px-5 text-xs font-semibold cursor-pointer ${
              profile?.onShift
                ? "apple-btn-primary"
                : "bg-[var(--surface-3)] text-[var(--ink-primary)] border apple-hairline"
            }`}
          >
            {profile?.onShift ? "On shift" : "Start shift"}
          </button>
        </div>
      </div>

      {error && (
        <div role="alert" className="p-3.5 rounded-[14px] bg-[var(--status-danger-soft)] text-[var(--status-danger)] text-xs font-medium">
          {error}
        </div>
      )}

      <div className="grid lg:grid-cols-3 gap-5">
        <div className="space-y-2.5">
          <h2 className="num-slashed text-xs font-semibold uppercase tracking-wide text-[var(--ink-secondary)]">
            Queue ({queue.length})
          </h2>
          {queue.length === 0 ? (
            <div className="apple-card rounded-[16px] p-8 text-center text-xs text-[var(--ink-secondary)]">
              No pending orders.
            </div>
          ) : (
            queue.map((ord) => {
              const selected = activeManifest?.orderReference === ord.orderReference;
              return (
                <button
                  key={ord.orderReference}
                  type="button"
                  onClick={() => void loadManifest(ord.orderReference)}
                  className={`w-full text-left p-4 rounded-[16px] border cursor-pointer space-y-1 ${
                    selected
                      ? "border-[var(--accent-border-safe)] bg-[var(--accent-soft)]"
                      : "apple-card hover:bg-[var(--surface-3)]"
                  }`}
                >
                  <div className="flex items-center justify-between gap-2 text-xs font-semibold">
                    <span className="num-slashed min-w-0 truncate font-mono text-[var(--ink-primary)]">{ord.orderReference}</span>
                    <span className="shrink-0 whitespace-nowrap text-[11px] text-[var(--ink-secondary)]">{ord.status}</span>
                  </div>
                  <div className="num-slashed text-xs text-[var(--ink-secondary)]">
                    {ord.items.length} SKU(s) • ₹{ord.totalAmount}
                  </div>
                </button>
              );
            })
          )}
        </div>

        <div className="lg:col-span-2">
          {!activeManifest ? (
            <div className="apple-card rounded-[16px] p-12 text-center text-sm text-[var(--ink-secondary)]">
              Select an order to view its aisle-sorted manifest.
            </div>
          ) : (
            <div className="apple-card rounded-[20px] p-5 space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-3 pb-3 border-b apple-hairline">
                <div className="min-w-0">
                  <div className="flex flex-wrap items-center gap-2.5">
                    <h2 className="num-slashed font-mono text-lg font-bold text-[var(--ink-primary)]">
                      {activeManifest.orderReference}
                    </h2>
                    <SlaBadge slaDeadline={activeManifest.slaDeadline} />
                  </div>
                  <p className="num-slashed text-xs text-[var(--ink-secondary)] mt-0.5">
                    Total ₹{activeManifest.totalAmount}
                  </p>
                </div>

                {activeManifest.status === "PLACED" && (
                  <button
                    type="button"
                    disabled={busy}
                    onClick={async () => {
                      setBusy(true);
                      try {
                        await apiFetch(`/picker/orders/${activeManifest.orderReference}/start`, { method: "POST" });
                        await refreshQueue();
                      } catch (e: unknown) {
                        setError(getErrorMessage(e));
                      } finally {
                        setBusy(false);
                      }
                    }}
                    className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full apple-btn-primary px-5 text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                  >
                    <Play className="w-3.5 h-3.5" /> Start picking
                  </button>
                )}

                {activeManifest.status === "PICKING" && (
                  <button
                    type="button"
                    disabled={busy || !activePhoto?.key}
                    onClick={async () => {
                      if (!activePhoto?.key) return;
                      setBusy(true);
                      try {
                        await apiFetch(`/picker/orders/${activeManifest.orderReference}/pack`, {
                          method: "POST",
                          body: JSON.stringify({ packedBagPhotoKey: activePhoto.key }),
                        });
                        showToast("Sealed & dispatched");
                        await refreshQueue();
                      } catch (e: unknown) {
                        setError(getErrorMessage(e));
                      } finally {
                        setBusy(false);
                      }
                    }}
                    className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full apple-btn-primary px-5 text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-45"
                  >
                    <CheckCircle2 className="w-3.5 h-3.5" /> Seal & dispatch
                  </button>
                )}
              </div>

              {activeManifest.status === "PICKING" && (
                <div className="p-3.5 rounded-[14px] bg-[var(--surface-3)] flex flex-wrap items-center justify-between gap-3 text-xs">
                  <div className="flex min-w-0 items-center gap-3">
                    {activePhoto?.url ? (
                      <img src={activePhoto.url} alt="Packed bag" className="w-14 h-10 rounded-[8px] object-cover" />
                    ) : (
                      <Camera className="w-5 h-5 shrink-0 text-[var(--ink-secondary)]" />
                    )}
                    <div className="min-w-0">
                      <div className="font-semibold text-[var(--ink-primary)]">Packed-bag photo (required)</div>
                      <div className="text-[var(--ink-secondary)]">
                        {activePhoto?.key ? "Photo ready" : "Capture before sealing"}
                      </div>
                    </div>
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <input
                      ref={bagInputRef}
                      type="file"
                      accept="image/*"
                      className="hidden"
                      onChange={(e) => {
                        const file = e.target.files?.[0];
                        if (file) void handleUploadPackedBagPhoto(activeManifest.orderReference, file, file.name, file.type || "image/jpeg");
                      }}
                    />
                    <button
                      type="button"
                      disabled={uploadingPhoto}
                      onClick={() => bagInputRef.current?.click()}
                      className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full bg-[var(--surface-1)] border apple-hairline px-4 text-[var(--ink-primary)] font-semibold cursor-pointer disabled:opacity-50"
                    >
                      Upload
                    </button>
                    <button
                      type="button"
                      disabled={uploadingPhoto}
                      onClick={() => captureQuickBagProof(activeManifest.orderReference)}
                      className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full apple-btn-primary px-4 font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                    >
                      {uploadingPhoto ? <Loader2 className="w-3 h-3 animate-spin" /> : <Camera className="w-3 h-3" />}
                      Snap proof
                    </button>
                  </div>
                </div>
              )}

              <div className="divide-y apple-hairline">
                {activeManifest.items.map((item) => {
                  const isPicked = item.pickStatus === "PICKED";
                  const isResolved = item.pickStatus === "SUBSTITUTED" || item.pickStatus === "UNAVAILABLE_REFUNDED";
                  return (
                    <div key={item.itemId} className="py-3.5 space-y-2.5">
                      <div className="flex flex-wrap items-center justify-between gap-3">
                        <div className="min-w-0 space-y-0.5">
                          <div className="flex flex-wrap items-center gap-2 text-sm">
                            <span className="num-slashed px-2 py-0.5 rounded bg-[var(--surface-3)] font-mono text-[11px] font-semibold">
                              {item.binLocation}
                            </span>
                            <span className="font-semibold text-[var(--ink-primary)] break-words">{item.productName}</span>
                            <span className="num-slashed shrink-0 text-xs font-bold">× {item.quantity}</span>
                          </div>
                          <div className="num-slashed text-xs text-[var(--ink-secondary)] break-words">
                            {item.sku} • {item.pickStatus}
                            {item.batchVerified && ` • Batch ${item.verifiedBatchCode}`}
                            {item.freshnessTag && ` • ${item.freshnessTag}`}
                          </div>
                        </div>

                        {activeManifest.status === "PICKING" && !isResolved && (
                          <div className="flex flex-wrap items-center gap-1.5 text-xs">
                            <input
                              value={batchDraft[item.itemId] ?? item.expectedBatchCode ?? ""}
                              onChange={(e) => setBatchDraft({ ...batchDraft, [item.itemId]: e.target.value })}
                              placeholder="Batch"
                              className="input-field w-28 h-11 px-2 rounded-[8px] font-mono num-slashed text-[11px]"
                            />
                            <button
                              type="button"
                              disabled={busy}
                              onClick={async () => {
                                const code = (batchDraft[item.itemId] ?? item.expectedBatchCode ?? "").trim();
                                setBusy(true);
                                try {
                                  await apiFetch(`/picker/orders/${activeManifest.orderReference}/items/${item.itemId}/verify-batch`, {
                                    method: "POST",
                                    body: JSON.stringify({ batchCode: code }),
                                  });
                                  showToast(`Verified ${code}`);
                                  await loadManifest(activeManifest.orderReference);
                                } catch (e: unknown) {
                                  setError(getErrorMessage(e));
                                } finally {
                                  setBusy(false);
                                }
                              }}
                              className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full bg-[var(--surface-3)] px-3 text-[var(--ink-primary)] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-50"
                            >
                              <ScanBarcode className="w-3.5 h-3.5" /> Verify
                            </button>
                            <button
                              type="button"
                              disabled={busy}
                              onClick={async () => {
                                setBusy(true);
                                try {
                                  await apiFetch(`/picker/orders/${activeManifest.orderReference}/items/${item.itemId}/toggle`, { method: "POST" });
                                  await loadManifest(activeManifest.orderReference);
                                } catch (e: unknown) {
                                  setError(getErrorMessage(e));
                                } finally {
                                  setBusy(false);
                                }
                              }}
                              className={`btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full px-4 font-semibold cursor-pointer disabled:opacity-50 ${
                                isPicked ? "apple-btn-primary" : "border apple-hairline bg-[var(--surface-1)] text-[var(--ink-primary)]"
                              }`}
                            >
                              {isPicked ? "Picked" : "Pick"}
                            </button>
                            <button
                              type="button"
                              onClick={() => setSubTarget(subTarget?.itemId === item.itemId ? null : item)}
                              className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full bg-[var(--status-warn-soft)] px-3 text-[var(--status-warn)] font-semibold inline-flex items-center gap-1 cursor-pointer"
                            >
                              <ArrowLeftRight className="w-3 h-3" /> Swap
                            </button>
                          </div>
                        )}
                      </div>

                      {subTarget?.itemId === item.itemId && (
                        <div className="flex flex-wrap gap-2 pt-1 text-xs">
                          {item.suggestedSubstitutes.map((alt) => (
                            <button
                              key={alt.sku}
                              type="button"
                              onClick={async () => {
                                await apiFetch(`/picker/orders/${activeManifest.orderReference}/items/${item.itemId}/substitute`, {
                                  method: "POST",
                                  body: JSON.stringify({ replacementSku: alt.sku, refundUnavailable: false }),
                                });
                                setSubTarget(null);
                                await refreshQueue();
                              }}
                              className="btn-tactile h-11 min-w-[44px] shrink-0 whitespace-nowrap rounded-full border apple-hairline bg-[var(--surface-1)] px-4 text-[var(--ink-primary)] font-medium cursor-pointer num-slashed"
                            >
                              {alt.name} (₹{alt.sellingPrice})
                            </button>
                          ))}
                          <button
                            type="button"
                            onClick={async () => {
                              await apiFetch(`/picker/orders/${activeManifest.orderReference}/items/${item.itemId}/substitute`, {
                                method: "POST",
                                body: JSON.stringify({ replacementSku: null, refundUnavailable: true }),
                              });
                              setSubTarget(null);
                              await refreshQueue();
                            }}
                            className="btn-tactile h-11 min-w-[44px] shrink-0 whitespace-nowrap rounded-full bg-[var(--status-danger-soft)] px-4 text-[var(--status-danger)] font-semibold inline-flex items-center gap-1 cursor-pointer num-slashed"
                          >
                            <Ban className="w-3 h-3" /> Refund ₹{item.lineTotal}
                          </button>
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            </div>
          )}
        </div>
      </div>
    </main>
  );
}

import { useEffect, useState, useCallback, useMemo, useRef } from "react";
import { PackageCheck, CheckCircle2, Camera, Loader2 } from "lucide-react";
import { apiFetch, getErrorMessage } from "../api/client";
import { uploadMediaViaPresignedPut } from "../api/media";
import { useAuth } from "../context/AuthContext";
import { useTrackingStomp } from "../hooks/useStompTopic";
import { useToast } from "../components/Toast";
import { RiderActiveDeliveryPanel } from "../components/map/RiderActiveDeliveryPanel";
import AnimatedNumber from "../components/ui/AnimatedNumber";
import type { LatLngPoint } from "../types/tracking";
import type { Order, RiderProfile } from "../types/flyck";

const DEFAULT_STORE_COORDS: LatLngPoint = { lat: 21.201, lng: 81.355 };
const DEFAULT_CUSTOMER_COORDS: LatLngPoint = { lat: 21.204, lng: 81.36 };

export default function RiderPage() {
  const { auth } = useAuth();
  const { showToast } = useToast();
  const [profile, setProfile] = useState<RiderProfile | null>(null);
  const [deliveries, setDeliveries] = useState<Order[]>([]);
  const [otpByOrder, setOtpByOrder] = useState<Record<string, string>>({});
  const [proofByOrder, setProofByOrder] = useState<Record<string, { key: string; url: string }>>({});
  const [activeSimOrderRef, setActiveSimOrderRef] = useState<string | null>(null);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const [uploadingProof, setUploadingProof] = useState(false);
  const proofInputRef = useRef<HTMLInputElement | null>(null);
  const proofTargetRef = useRef<string | null>(null);

  const refreshAll = useCallback(async () => {
    try {
      const [prof, active] = await Promise.all([
        apiFetch<RiderProfile>("/rider/profile"),
        apiFetch<Order[]>("/rider/deliveries"),
      ]);
      setProfile(prof);
      setDeliveries(active);
      setError("");
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  }, []);

  useEffect(() => {
    let active = true;
    Promise.all([
      apiFetch<RiderProfile>("/rider/profile"),
      apiFetch<Order[]>("/rider/deliveries"),
    ])
      .then(([prof, orders]) => {
        if (!active) return;
        setProfile(prof);
        setDeliveries(orders);
        setError("");
      })
      .catch((err: unknown) => {
        if (active) setError(getErrorMessage(err));
      });
    return () => {
      active = false;
    };
  }, []);

  const subscriptions = useMemo(
    () =>
      deliveries.map((d) => ({
        topic: `/topic/orders/${d.orderReference}`,
        onMessage: () => void refreshAll(),
      })),
    [deliveries, refreshAll],
  );

  const { connected: stompConnected, publishLocationPing } = useTrackingStomp({
    enabled: deliveries.length > 0 && Boolean(auth?.token),
    token: auth?.token,
    subscriptions,
  });

  const sendLocationPing = useCallback(
    async (point: LatLngPoint, orderRef: string) => {
      const ok = publishLocationPing({
        orderId: orderRef,
        lat: point.lat,
        lng: point.lng,
        timestamp: new Date().toISOString(),
      });
      if (!ok) {
        await apiFetch("/rider/location", {
          method: "POST",
          body: JSON.stringify({
            latitude: point.lat,
            longitude: point.lng,
            activeOrderReference: orderRef,
          }),
        });
      }
    },
    [publishLocationPing],
  );

  const handleUploadProof = async (orderRef: string, blob: Blob, filename: string, contentType: string) => {
    setUploadingProof(true);
    try {
      const uploaded = await uploadMediaViaPresignedPut("delivery-proofs", blob, filename, contentType);
      setProofByOrder((prev) => ({ ...prev, [orderRef]: { key: uploaded.objectKey, url: uploaded.publicUrl } }));
      showToast("Delivery proof uploaded");
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setUploadingProof(false);
    }
  };

  const baseEarnings = Number(profile?.totalBaseEarnings ?? 0);
  const tipsEarned = Number(profile?.totalTipsEarned ?? 0);

  return (
    <main className="max-w-5xl mx-auto px-3 sm:px-6 py-6 space-y-5">
      <div className="apple-card rounded-[20px] p-5 flex flex-wrap items-center justify-between gap-4">
        <div className="min-w-0">
          <p className="num-slashed text-xs font-semibold uppercase tracking-wider text-[var(--accent-text-safe)]">
            {profile?.vehicleNumber ?? "—"} • {stompConnected ? "Telemetry live" : "Standby"}
          </p>
          <h1 className="font-display text-2xl font-bold text-[var(--ink-primary)]">
            Rider Console
          </h1>
        </div>

        <button
          type="button"
          disabled={busy || !profile}
          onClick={async () => {
            if (!profile) return;
            setBusy(true);
            try {
              const updated = await apiFetch<RiderProfile>(`/rider/status?online=${!profile.online}`, { method: "POST" });
              setProfile(updated);
              if (!updated.online) setActiveSimOrderRef(null);
              showToast(updated.online ? "Online" : "Offline", "info");
              await refreshAll();
            } catch (e: unknown) {
              setError(getErrorMessage(e));
            } finally {
              setBusy(false);
            }
          }}
          className={`btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full px-5 text-xs font-semibold cursor-pointer disabled:opacity-50 ${
            profile?.online ? "apple-btn-primary" : "bg-[var(--surface-3)] border apple-hairline text-[var(--ink-primary)]"
          }`}
        >
          {profile?.online ? "Online" : "Go online"}
        </button>
      </div>

      <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3 sm:gap-3">
        <div className="apple-card rounded-[20px] p-4">
          <div className="text-xs text-[var(--ink-secondary)]">Total payout</div>
          <div className="num-slashed text-xl font-bold text-[var(--ink-primary)] mt-1">
            <AnimatedNumber value={baseEarnings + tipsEarned} decimals={2} prefix="₹" className="num-slashed" />
          </div>
        </div>
        <div className="apple-card rounded-[20px] p-4">
          <div className="text-xs text-[var(--ink-secondary)]">Base + surge</div>
          <div className="num-slashed text-xl font-bold text-[var(--ink-primary)] mt-1">
            <AnimatedNumber value={baseEarnings} decimals={2} prefix="₹" className="num-slashed" />
          </div>
        </div>
        <div className="apple-card rounded-[20px] p-4">
          <div className="text-xs text-[var(--ink-secondary)]">Tips (100%)</div>
          <div className="num-slashed text-xl font-bold text-[var(--accent-text-safe)] mt-1">
            <AnimatedNumber value={tipsEarned} decimals={2} prefix="₹" className="num-slashed" />
          </div>
        </div>
      </div>

      {error && (
        <div role="alert" className="p-3.5 rounded-[14px] bg-[var(--status-danger-soft)] text-[var(--status-danger)] text-xs font-medium">
          {error}
        </div>
      )}

      <input
        ref={proofInputRef}
        type="file"
        accept="image/*"
        className="hidden"
        onChange={(e) => {
          const file = e.target.files?.[0];
          const ref = proofTargetRef.current;
          if (file && ref) void handleUploadProof(ref, file, file.name, file.type || "image/jpeg");
        }}
      />

      {deliveries.length === 0 ? (
        <div className="apple-card rounded-[18px] p-10 text-center text-sm text-[var(--ink-secondary)]">
          No assigned deliveries right now.
        </div>
      ) : (
        deliveries.map((ord) => {
          const storeLocation =
            typeof ord.storeLat === "number" && typeof ord.storeLng === "number"
              ? { lat: ord.storeLat, lng: ord.storeLng }
              : DEFAULT_STORE_COORDS;
          const customerLocation =
            Number.isFinite(ord.deliveryLat) && Number.isFinite(ord.deliveryLng)
              ? { lat: ord.deliveryLat, lng: ord.deliveryLng }
              : DEFAULT_CUSTOMER_COORDS;
          const proof = proofByOrder[ord.orderReference];
          return (
            <div key={ord.orderReference} className="apple-card rounded-[20px] p-5 space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="min-w-0">
                  <div className="num-slashed font-mono font-bold text-[var(--ink-primary)] break-words">
                    {ord.orderReference} • {ord.status.replaceAll("_", " ")}
                  </div>
                  <div className="num-slashed text-xs text-[var(--ink-secondary)] mt-0.5 break-words">
                    {ord.deliveryAddress} • {ord.paymentMethod === "COD" ? `Collect ₹${ord.totalAmount}` : "Prepaid"}
                  </div>
                </div>
              </div>

              <RiderActiveDeliveryPanel
                orderReference={ord.orderReference}
                orderStatus={ord.status}
                storeLocation={storeLocation}
                customerLocation={customerLocation}
                isSimulating={activeSimOrderRef === ord.orderReference}
                onToggleSim={(next) => setActiveSimOrderRef(next ? ord.orderReference : null)}
                onSendPing={sendLocationPing}
                onSimComplete={(ref) => showToast(`Arrived at ${ref}`, "info")}
                onSimError={(err) => setError(getErrorMessage(err))}
                onManualPingSuccess={() => showToast("GPS ping sent", "info")}
              />

              <div className="pt-3 border-t apple-hairline flex flex-wrap items-center justify-between gap-3">
                {ord.status === "PACKED" && (
                  <button
                    type="button"
                    disabled={busy}
                    onClick={async () => {
                      setBusy(true);
                      try {
                        await apiFetch(`/rider/orders/${ord.orderReference}/pickup`, { method: "POST" });
                        await refreshAll();
                      } catch (e: unknown) {
                        setError(getErrorMessage(e));
                      } finally {
                        setBusy(false);
                      }
                    }}
                    className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full apple-btn-primary px-5 text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                  >
                    <PackageCheck className="w-4 h-4" /> Confirm pickup
                  </button>
                )}

                {ord.status === "OUT_FOR_DELIVERY" && (
                  <div className="flex flex-wrap items-center justify-between gap-3 w-full">
                    <div className="flex flex-wrap items-center gap-2 text-xs">
                      {proof?.url && <img src={proof.url} alt="Drop proof" className="w-12 h-9 rounded-[6px] object-cover" />}
                      <button
                        type="button"
                        disabled={uploadingProof}
                        onClick={() => { proofTargetRef.current = ord.orderReference; proofInputRef.current?.click(); }}
                        className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full bg-[var(--surface-3)] px-4 text-[var(--ink-primary)] font-semibold cursor-pointer disabled:opacity-50"
                      >
                        Upload proof
                      </button>
                      <button
                        type="button"
                        disabled={uploadingProof}
                        onClick={() => {
                          const c = document.createElement("canvas");
                          c.width = 640; c.height = 400;
                          const ctx = c.getContext("2d");
                          if (ctx) {
                            ctx.fillStyle = "#141416"; ctx.fillRect(0, 0, 640, 400);
                            ctx.fillStyle = "#f5f5f7"; ctx.font = "bold 20px sans-serif";
                            ctx.fillText(`Drop Proof • ${ord.orderReference}`, 40, 80);
                          }
                          c.toBlob((b) => { if (b) void handleUploadProof(ord.orderReference, b, `drop-${ord.orderReference}.jpg`, "image/jpeg"); }, "image/jpeg", 0.9);
                        }}
                        className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full border apple-hairline bg-[var(--surface-1)] px-4 text-[var(--ink-primary)] font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                      >
                        {uploadingProof ? <Loader2 className="w-3.5 h-3.5 animate-spin" /> : <Camera className="w-3.5 h-3.5" />}
                        Snap
                      </button>
                    </div>

                    <div className="flex flex-wrap items-center gap-2">
                      <button
                        type="button"
                        disabled={busy}
                        onClick={async () => {
                          setBusy(true);
                          try {
                            await apiFetch(`/rider/orders/${ord.orderReference}/regenerate-otp`, { method: "POST" });
                            setOtpByOrder((prev) => ({ ...prev, [ord.orderReference]: "" }));
                            showToast("New OTP sent to the customer", "info");
                          } catch (e: unknown) {
                            setError(getErrorMessage(e));
                          } finally {
                            setBusy(false);
                          }
                        }}
                        className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full bg-[var(--surface-3)] border apple-hairline px-4 text-[var(--ink-primary)] text-xs font-semibold cursor-pointer disabled:opacity-50"
                      >
                        Reset OTP
                      </button>
                      <input
                        maxLength={4}
                        inputMode="numeric"
                        placeholder="OTP"
                        value={otpByOrder[ord.orderReference] ?? ""}
                        onChange={(e) => setOtpByOrder({ ...otpByOrder, [ord.orderReference]: e.target.value })}
                        aria-label={`Delivery OTP for ${ord.orderReference}`}
                        className="input-field w-24 h-11 shrink-0 px-3 rounded-[10px] font-mono num-slashed text-sm tracking-widest text-center"
                      />
                      <button
                        type="button"
                        disabled={busy}
                        onClick={async () => {
                          const otp = (otpByOrder[ord.orderReference] ?? "").trim();
                          if (otp.length !== 4) { setError("Enter 4-digit OTP"); return; }
                          setBusy(true);
                          try {
                            await apiFetch(`/rider/orders/${ord.orderReference}/deliver`, {
                              method: "POST",
                              body: JSON.stringify({
                                otp,
                                deliveryPhotoKey: proof?.key ?? null,
                              }),
                            });
                            setActiveSimOrderRef(null);
                            showToast(`Delivered ${ord.orderReference}`);
                            await refreshAll();
                          } catch (e: unknown) {
                            setError(getErrorMessage(e));
                          } finally {
                            setBusy(false);
                          }
                        }}
                        className="btn-tactile h-11 shrink-0 whitespace-nowrap rounded-full apple-btn-primary px-5 text-xs font-semibold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50"
                      >
                        <CheckCircle2 className="w-4 h-4" /> Complete
                      </button>
                    </div>
                  </div>
                )}
              </div>
            </div>
          );
        })
      )}
    </main>
  );
}

import { useState } from "react";
import { X, Plus, Copy, Lock, CheckCircle2 } from "lucide-react";
import { apiFetch, getErrorMessage } from "../../api/client";
import { useStompTopic } from "../../hooks/useStompTopic";
import { useToast } from "../Toast";
import type { SharedCartSession, StoreCatalogItem } from "../../types/flyck";

interface SharedCartModalProps {
  open: boolean;
  storeId: number;
  catalog: StoreCatalogItem[];
  deliveryAddress: string;
  coords: { lat: number; lng: number };
  demoPaymentsEnabled?: boolean;
  onClose: () => void;
  onOrderCommitted: () => void;
}

export default function SharedCartModal({
  open,
  storeId,
  catalog,
  deliveryAddress,
  coords,
  demoPaymentsEnabled = false,
  onClose,
  onOrderCommitted,
}: SharedCartModalProps) {
  const { showToast } = useToast();
  const [session, setSession] = useState<SharedCartSession | null>(null);
  const [joinIdInput, setJoinIdInput] = useState("");
  const [inviteCodeInput, setInviteCodeInput] = useState("");
  const [splitMode, setSplitMode] = useState<"EQUAL" | "BY_ITEM">("EQUAL");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");

  useStompTopic<SharedCartSession>(
    open && session ? `/topic/cart.${session.sessionId}` : null,
    (updated) => {
      setSession(updated);
      if (updated.committedOrderReference) onOrderCommitted();
    },
  );

  if (!open) return null;

  const createSession = async () => {
    setBusy(true);
    setError("");
    try {
      const created = await apiFetch<SharedCartSession>("/shared-cart", {
        method: "POST",
        body: JSON.stringify({ storeId }),
      });
      setSession(created);
      showToast(`Created ${created.sessionId}`);
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const joinSession = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!joinIdInput.trim()) return;
    setBusy(true);
    setError("");
    try {
      const joined = await apiFetch<SharedCartSession>(
        `/shared-cart/${joinIdInput.trim().toUpperCase()}/join`,
        {
          method: "POST",
          body: JSON.stringify({ inviteCode: inviteCodeInput.trim() }),
        },
      );
      setSession(joined);
      showToast(`Joined ${joined.sessionId}`);
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const addItem = async (sku: string, quantity: number) => {
    if (!session) return;
    setBusy(true);
    setError("");
    try {
      const updated = await apiFetch<SharedCartSession>(
        `/shared-cart/${session.sessionId}/items`,
        { method: "POST", body: JSON.stringify({ sku, quantity }) },
      );
      setSession(updated);
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const lockSplit = async () => {
    if (!session) return;
    setBusy(true);
    setError("");
    try {
      const updated = await apiFetch<SharedCartSession>(
        `/shared-cart/${session.sessionId}/lock-split?splitMode=${splitMode}`,
        { method: "POST" },
      );
      setSession(updated);
      showToast("Split UPI links ready");
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const payMyShare = async () => {
    if (!session) return;
    if (!demoPaymentsEnabled) {
      setError(
        "Share payment confirmation is disabled in this deployment. Split payments settle via the payment gateway webhook.",
      );
      return;
    }
    setBusy(true);
    setError("");
    try {
      const updated = await apiFetch<SharedCartSession>(
        `/shared-cart/${session.sessionId}/pay-share`,
        {
          method: "POST",
          body: JSON.stringify({
            deliveryAddress,
            deliveryLat: coords.lat,
            deliveryLng: coords.lng,
          }),
        },
      );
      setSession(updated);
      if (updated.committedOrderReference) {
        showToast(`Dispatched ${updated.committedOrderReference}`);
        onOrderCommitted();
      } else {
        showToast("Your share is paid");
      }
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-end md:items-center justify-center bg-black/40 p-0 md:p-4">
      <div className="absolute inset-0" onClick={onClose} aria-hidden="true" />
      <div className="relative w-full md:max-w-xl max-h-[90dvh] overflow-y-auto apple-sheet-glass border rounded-t-[18px] md:rounded-[18px] p-5 space-y-4 text-xs animate-apple-sheet">
        <div className="flex items-center justify-between">
          <h3 className="font-display text-lg font-bold text-[var(--flyck-text)]">
            Shared Cart & Split UPI
          </h3>
          <button
            type="button"
            onClick={onClose}
            className="w-9 h-9 rounded-full bg-[var(--flyck-studio)] flex items-center justify-center cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {error && (
          <div className="p-3 rounded-[12px] bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] font-medium">
            {error}
          </div>
        )}

        {!session ? (
          <div className="grid sm:grid-cols-2 gap-3">
            <div className="p-4 rounded-[14px] bg-[var(--flyck-studio)] space-y-3">
              <div className="font-semibold text-sm text-[var(--flyck-text)]">
                Start a session
              </div>
              <p className="text-[var(--flyck-text-secondary)]">
                Invite friends to add items and split the bill via UPI links.
              </p>
              <button
                type="button"
                disabled={busy}
                onClick={() => void createSession()}
                className="w-full h-10 rounded-full apple-btn-primary font-semibold cursor-pointer"
              >
                Create cart
              </button>
            </div>
            <form
              onSubmit={(e) => void joinSession(e)}
              className="p-4 rounded-[14px] bg-[var(--flyck-studio)] space-y-3"
            >
              <div className="font-semibold text-sm text-[var(--flyck-text)]">
                Join by code
              </div>
              <input
                value={joinIdInput}
                onChange={(e) => setJoinIdInput(e.target.value)}
                placeholder="Session ID (SC-...)"
                className="input-field w-full h-10 px-3 rounded-[10px] font-mono uppercase"
              />
              <input
                value={inviteCodeInput}
                onChange={(e) => setInviteCodeInput(e.target.value)}
                placeholder="Invite code"
                className="input-field w-full h-10 px-3 rounded-[10px] font-mono"
              />
              <button
                type="submit"
                disabled={busy}
                className="w-full h-10 rounded-full border border-[var(--flyck-border-strong)] bg-[var(--flyck-surface)] font-semibold cursor-pointer"
              >
                Join session
              </button>
            </form>
          </div>
        ) : (
          <div className="space-y-4">
            <div className="p-3 rounded-[12px] bg-[var(--flyck-studio)] flex items-center justify-between gap-2">
              <div>
                <div className="font-mono font-bold text-[var(--flyck-text)]">
                  {session.sessionId} • {session.status}
                </div>
                <div className="font-mono text-[11px] text-[var(--flyck-accent-text)]">
                  Invite: {session.inviteCode}
                </div>
                <div className="text-[var(--flyck-text-secondary)]">
                  {session.members.map((m) => m.name).join(", ")}
                </div>
              </div>
              <button
                type="button"
                onClick={() => {
                  void navigator.clipboard?.writeText(session.sessionId);
                  showToast("Session ID copied", "info");
                }}
                className="h-8 px-3 rounded-full bg-[var(--flyck-surface)] border apple-hairline font-semibold inline-flex items-center gap-1 cursor-pointer"
              >
                <Copy className="w-3 h-3" /> Copy
              </button>
            </div>

            {session.status === "OPEN" && catalog.length > 0 && (
              <div className="flex flex-wrap gap-1.5 max-h-28 overflow-y-auto">
                {catalog.filter((c) => c.inStock).slice(0, 8).map((c) => {
                  const qty = session.items.find((i) => i.sku === c.sku)?.quantity ?? 0;
                  return (
                    <button
                      key={c.sku}
                      type="button"
                      disabled={busy}
                      onClick={() => void addItem(c.sku, qty + 1)}
                      className="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-full border apple-hairline bg-[var(--flyck-surface)] text-[var(--flyck-text)] cursor-pointer"
                    >
                      <Plus className="w-3 h-3 text-[var(--flyck-accent-text)]" />
                      {c.name}
                    </button>
                  );
                })}
              </div>
            )}

            <div className="divide-y apple-hairline">
              {session.items.map((item) => (
                <div key={item.sku} className="py-2 flex items-center justify-between">
                  <div>
                    <div className="font-semibold text-[var(--flyck-text)]">
                      {item.quantity} × {item.productName}
                    </div>
                    <div className="text-[11px] text-[var(--flyck-text-secondary)]">
                      Added by {item.addedByName}
                    </div>
                  </div>
                  <div className="font-bold tabular-nums">
                    ₹{(Number(item.unitPrice) * item.quantity).toFixed(2)}
                  </div>
                </div>
              ))}
            </div>

            {session.status === "OPEN" && session.items.length > 0 && (
              <div className="flex items-center justify-between gap-2">
                <select
                  value={splitMode}
                  onChange={(e) => setSplitMode(e.target.value as "EQUAL" | "BY_ITEM")}
                  className="input-field h-10 px-3 rounded-[10px]"
                >
                  <option value="EQUAL">Split equally</option>
                  <option value="BY_ITEM">Split by item</option>
                </select>
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => void lockSplit()}
                  className="h-10 px-4 rounded-full apple-btn-primary font-semibold inline-flex items-center gap-1.5 cursor-pointer"
                >
                  <Lock className="w-3.5 h-3.5" /> Lock & split UPI
                </button>
              </div>
            )}

            {session.splitShares.length > 0 && (
              <div className="space-y-2">
                {session.splitShares.map((sh) => (
                  <div
                    key={sh.userId}
                    className="p-3 rounded-[12px] bg-[var(--flyck-studio)] flex items-center justify-between gap-2"
                  >
                    <div className="min-w-0">
                      <div className="font-semibold text-[var(--flyck-text)]">{sh.name}</div>
                      <div className="font-mono text-[10px] text-[var(--flyck-text-secondary)] truncate max-w-[240px]">
                        {sh.upiDeepLink}
                      </div>
                    </div>
                    <div className="text-right tabular-nums shrink-0">
                      <div className="font-bold">₹{sh.amountInr}</div>
                      <div className={`text-[10px] font-semibold ${sh.status === "PAID" ? "text-[var(--flyck-accent-text)]" : "text-[var(--flyck-warn)]"}`}>
                        {sh.status}
                      </div>
                    </div>
                  </div>
                ))}
                {session.status === "PAYMENT_LOCKED" && (
                  demoPaymentsEnabled ? (
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() => void payMyShare()}
                      className="w-full h-11 rounded-full apple-btn-primary font-semibold cursor-pointer"
                    >
                      Pay my share
                    </button>
                  ) : (
                    <div className="p-3 rounded-[12px] bg-[var(--flyck-studio)] text-[var(--flyck-text-secondary)] font-medium">
                      Share payment confirmation is disabled in this deployment. Split payments settle via the payment gateway webhook.
                    </div>
                  )
                )}
                {session.status === "SETTLED" && (
                  <div className="p-3 rounded-[12px] bg-[var(--flyck-accent-soft)] text-[var(--flyck-accent-text)] font-semibold flex items-center gap-2">
                    <CheckCircle2 className="w-4 h-4" /> Dispatched: {session.committedOrderReference}
                  </div>
                )}
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  );
}

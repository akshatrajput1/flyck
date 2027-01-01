import { useEffect, useRef, useState } from "react";
import { X, Plus, Copy, Lock } from "lucide-react";
import { apiFetch, getErrorMessage } from "../../api/client";
import { useStompTopic } from "../../hooks/useStompTopic";
import { useToast } from "../Toast";
import { CountUp, GenieDialog, Pressable, SegmentedTabs, TextMorph } from "../../motion";
import CheckmarkDraw from "../ui/CheckmarkDraw";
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
  const [copied, setCopied] = useState(false);
  const copyTimer = useRef<number | undefined>(undefined);

  useEffect(() => () => window.clearTimeout(copyTimer.current), []);

  useStompTopic<SharedCartSession>(
    open && session ? `/topic/cart.${session.sessionId}` : null,
    (updated) => {
      setSession(updated);
      if (updated.committedOrderReference) onOrderCommitted();
    },
  );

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

  const copySession = () => {
    if (!session) return;
    void navigator.clipboard?.writeText(session.sessionId);
    setCopied(true);
    window.clearTimeout(copyTimer.current);
    copyTimer.current = window.setTimeout(() => setCopied(false), 1800);
    showToast("Session ID copied", "info");
  };

  const FIELD = "input-field w-full h-11 px-3 rounded-[12px] text-sm";

  return (
    <GenieDialog
      open={open}
      onClose={onClose}
      label="Shared cart"
      className="fixed inset-x-0 bottom-0 md:static md:mx-auto md:w-[min(36rem,calc(100vw-2rem))]"
    >
      <div className="max-h-[90dvh] overflow-y-auto overscroll-contain rounded-t-[24px] bg-[var(--surface-1)] p-5 pb-[calc(1.25rem+env(safe-area-inset-bottom))] text-[var(--ink-primary)] shadow-[0_-1px_0_var(--border-subtle)] md:rounded-[24px] md:p-6">
        <div className="flex items-start justify-between gap-3">
          <div className="min-w-0 space-y-1">
            <h2 className="font-display text-xl font-bold text-balance">Shop together, split the bill</h2>
            <p className="text-sm text-[var(--ink-secondary)]">
              Friends add items to one cart and each pays their share by UPI.
            </p>
          </div>
          <Pressable
            onClick={onClose}
            aria-label="Close"
            className="flex h-11 w-11 shrink-0 items-center justify-center rounded-full bg-[var(--surface-3)] cursor-pointer"
          >
            <X className="h-4 w-4" />
          </Pressable>
        </div>

        {error && (
          <div
            role="alert"
            className="mt-4 rounded-[12px] bg-[var(--flyck-danger-soft)] p-3 text-xs font-medium text-[var(--flyck-danger)]"
          >
            {error}
          </div>
        )}

        {!session ? (
          <div className="mt-4 grid gap-3 sm:grid-cols-2">
            <div className="space-y-3 rounded-[16px] bg-[var(--surface-3)] p-4">
              <h3 className="text-sm font-semibold">Start a new cart</h3>
              <p className="text-sm text-[var(--ink-secondary)]">
                You get a code to share with friends.
              </p>
              <Pressable
                disabled={busy}
                onClick={() => void createSession()}
                className="apple-btn-primary flex h-11 w-full items-center justify-center rounded-full text-sm font-bold cursor-pointer disabled:opacity-60"
              >
                Create cart
              </Pressable>
            </div>
            <form
              onSubmit={(e) => void joinSession(e)}
              className="space-y-3 rounded-[16px] bg-[var(--surface-3)] p-4"
            >
              <h3 className="text-sm font-semibold">Join with a code</h3>
              <input
                value={joinIdInput}
                onChange={(e) => setJoinIdInput(e.target.value)}
                aria-label="Cart ID"
                placeholder="Cart ID, for example SC-1234"
                className={`${FIELD} uppercase`}
              />
              <input
                value={inviteCodeInput}
                onChange={(e) => setInviteCodeInput(e.target.value)}
                aria-label="Invite code"
                placeholder="Invite code"
                className={FIELD}
              />
              <Pressable
                type="submit"
                disabled={busy}
                className="flex h-11 w-full items-center justify-center rounded-full bg-[var(--surface-2)] text-sm font-semibold cursor-pointer disabled:opacity-60"
              >
                Join cart
              </Pressable>
            </form>
          </div>
        ) : (
          <div className="mt-4 space-y-4">
            <div className="flex items-center justify-between gap-3 rounded-[16px] bg-[var(--surface-3)] p-4">
              <div className="min-w-0">
                <div className="num-slashed text-sm font-bold">
                  {session.sessionId} <span className="font-medium text-[var(--ink-secondary)]">• {session.status}</span>
                </div>
                <div className="num-slashed text-xs text-[var(--flyck-accent-text)]">
                  Invite code {session.inviteCode}
                </div>
                <div className="truncate text-xs text-[var(--ink-secondary)]">
                  {session.members.map((m) => m.name).join(", ")}
                </div>
              </div>
              <Pressable
                onClick={copySession}
                className="inline-flex min-h-[44px] shrink-0 items-center gap-2 rounded-full bg-[var(--surface-2)] px-4 text-sm font-semibold cursor-pointer"
              >
                {copied ? (
                  <CheckmarkDraw size={16} ariaLabel="Copied" />
                ) : (
                  <Copy className="h-4 w-4" />
                )}
                <TextMorph text={copied ? "Copied" : "Copy ID"} />
              </Pressable>
            </div>

            {session.status === "OPEN" && catalog.length > 0 && (
              <div className="space-y-2">
                <h3 className="text-sm font-semibold text-[var(--ink-secondary)]">Quick add</h3>
                <div className="flex max-h-32 flex-wrap gap-2 overflow-y-auto">
                  {catalog.filter((c) => c.inStock).slice(0, 8).map((c) => {
                    const qty = session.items.find((i) => i.sku === c.sku)?.quantity ?? 0;
                    return (
                      <Pressable
                        key={c.sku}
                        disabled={busy}
                        onClick={() => void addItem(c.sku, qty + 1)}
                        className="inline-flex min-h-[44px] items-center gap-1.5 rounded-full bg-[var(--surface-3)] px-4 text-sm cursor-pointer disabled:opacity-60"
                      >
                        <Plus className="h-4 w-4 text-[var(--flyck-accent-text)]" />
                        {c.name}
                      </Pressable>
                    );
                  })}
                </div>
              </div>
            )}

            <ul className="space-y-2">
              {session.items.map((item) => (
                <li
                  key={item.sku}
                  className="flex items-center justify-between gap-3 rounded-[12px] bg-[var(--surface-3)] px-3 py-2.5"
                >
                  <div className="min-w-0">
                    <div className="truncate text-sm font-semibold">
                      <span className="num-slashed">{item.quantity}</span> × {item.productName}
                    </div>
                    <div className="truncate text-xs text-[var(--ink-secondary)]">
                      Added by {item.addedByName}
                    </div>
                  </div>
                  <div className="num-slashed shrink-0 text-sm font-bold">
                    ₹{(Number(item.unitPrice) * item.quantity).toFixed(2)}
                  </div>
                </li>
              ))}
            </ul>

            {session.status === "OPEN" && session.items.length > 0 && (
              <div className="space-y-3">
                <SegmentedTabs
                  label="How to split"
                  value={splitMode}
                  fullWidth
                  onChange={(id) => setSplitMode(id as "EQUAL" | "BY_ITEM")}
                  tabs={[
                    { id: "EQUAL", label: "Split equally" },
                    { id: "BY_ITEM", label: "Split by item" },
                  ]}
                />
                <Pressable
                  disabled={busy}
                  onClick={() => void lockSplit()}
                  className="apple-btn-primary flex h-12 w-full items-center justify-center gap-2 rounded-full text-sm font-bold cursor-pointer disabled:opacity-60"
                >
                  <Lock className="h-4 w-4" /> Lock cart and split
                </Pressable>
              </div>
            )}

            {session.splitShares.length > 0 && (
              <div className="space-y-2">
                <h3 className="text-sm font-semibold text-[var(--ink-secondary)]">Each person pays</h3>
                {session.splitShares.map((sh) => (
                  <div
                    key={sh.userId}
                    className="flex items-center justify-between gap-3 rounded-[12px] bg-[var(--surface-3)] p-3"
                  >
                    <div className="min-w-0 flex-1">
                      <div className="truncate text-sm font-semibold">{sh.name}</div>
                      <div
                        className={`text-xs font-medium ${sh.status === "PAID" ? "text-[var(--flyck-accent-text)]" : "text-[var(--flyck-warn)]"}`}
                      >
                        {sh.status === "PAID" ? "Paid" : "Waiting to pay"}
                      </div>
                    </div>
                    <div className="num-slashed shrink-0 text-base font-bold">
                      <CountUp value={Number(sh.amountInr)} kind="inr" />
                    </div>
                  </div>
                ))}
                {session.status === "PAYMENT_LOCKED" &&
                  (demoPaymentsEnabled ? (
                    <Pressable
                      disabled={busy}
                      onClick={() => void payMyShare()}
                      className="apple-btn-primary flex h-12 w-full items-center justify-center rounded-full text-sm font-bold cursor-pointer disabled:opacity-60"
                    >
                      Pay my share
                    </Pressable>
                  ) : (
                    <div className="rounded-[12px] bg-[var(--surface-3)] p-3 text-sm text-[var(--ink-secondary)]">
                      Paying your share from here is switched off in this deployment. Shares are
                      confirmed automatically once the payment goes through.
                    </div>
                  ))}
                {session.status === "SETTLED" && (
                  <div className="flex items-center gap-2 rounded-[12px] bg-[var(--flyck-accent-soft)] p-3 text-sm font-semibold text-[var(--flyck-accent-text)]">
                    <CheckmarkDraw size={18} ariaLabel="Order placed" />
                    <span>
                      Order placed:{" "}
                      <span className="num-slashed">{session.committedOrderReference}</span>
                    </span>
                  </div>
                )}
              </div>
            )}
          </div>
        )}
      </div>
    </GenieDialog>
  );
}

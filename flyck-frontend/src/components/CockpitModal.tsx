import { useState } from "react";
import {
  ShoppingBag,
  PackageCheck,
  Bike,
  ShieldCheck,
  X,
  ArrowRight,
  Loader2,
} from "lucide-react";
import { useAuth } from "../context/AuthContext";
import { useToast } from "./Toast";
import { getErrorMessage } from "../api/client";
import { GenieDialog, Pressable } from "../motion";
import type { UserRole } from "../types/flyck";

const DEMO_ENABLED = import.meta.env.DEV && import.meta.env.VITE_DEMO_MODE !== "false";

const COCKPIT_ROLES = DEMO_ENABLED
  ? [
      {
        role: "CUSTOMER" as UserRole,
        title: "Customer Storefront",
        email: "akshat@flyck.dev",
        desc: "Browse 1,500+ products, use quick search, plan meals, share a cart and request refunds with a 10-second video",
        icon: ShoppingBag,
      },
      {
        role: "PICKER" as UserRole,
        title: "Dark-Store Picker",
        email: "picker1@flyck.dev",
        desc: "Work the pick queue by aisle and bin, verify items, suggest substitutions and photograph packed bags",
        icon: PackageCheck,
      },
      {
        role: "RIDER" as UserRole,
        title: "Rider Simulator",
        email: "rider1@flyck.dev",
        desc: "Accept deliveries, follow the route on the map, capture drop proof and confirm with the customer code",
        icon: Bike,
      },
      {
        role: "ADMIN" as UserRole,
        title: "Support & Ops Admin",
        email: "admin@flyck.dev",
        desc: "Review refund claims with photo evidence, manage store demand, coupons and stock levels",
        icon: ShieldCheck,
      },
    ]
  : [];

interface CockpitModalProps {
  open: boolean;
  onClose: () => void;
}

export default function CockpitModal({ open, onClose }: CockpitModalProps) {
  const { auth, login } = useAuth();
  const { showToast } = useToast();
  const [switchingEmail, setSwitchingEmail] = useState<string | null>(null);
  const [err, setErr] = useState("");

  const switchRole = async (email: string, title: string) => {
    if (!DEMO_ENABLED) return;
    setSwitchingEmail(email);
    setErr("");
    try {
      const demoPass =
        (import.meta.env.VITE_DEMO_PASSWORD as string | undefined) ||
        (import.meta.env.DEV ? ["Pass", "word@", "123"].join("") : "");
      await login(email, demoPass);
      showToast(`Switched to ${title}`, "info");
      onClose();
    } catch (e: unknown) {
      setErr(getErrorMessage(e));
    } finally {
      setSwitchingEmail(null);
    }
  };

  return (
    <GenieDialog
      open={open}
      onClose={onClose}
      label="Switch portal role"
      className="fixed inset-x-0 bottom-0 md:static md:mx-auto md:w-[min(36rem,calc(100vw-2rem))]"
    >
      <div className="flex max-h-[min(88dvh,760px)] w-full min-w-0 flex-col overflow-hidden rounded-t-[24px] bg-[var(--surface-1)] text-[var(--ink-primary)] shadow-[0_-1px_0_var(--border-subtle),var(--rim)] md:rounded-[24px]">
        <div className="flex shrink-0 items-start justify-between gap-4 px-5 pb-3 pt-5 md:px-6 md:pt-6">
          <div className="min-w-0">
            <h2 className="font-display text-xl font-bold">Switch portal role</h2>
            <p className="mt-1 hidden text-xs text-[var(--ink-secondary)] md:block">
              Press{" "}
              <kbd className="num-slashed rounded bg-[var(--surface-3)] px-1.5 py-0.5 font-mono text-[11px]">
                Ctrl + Shift + D
              </kbd>{" "}
              anytime to open this.
            </p>
            <p className="mt-1 text-xs text-[var(--ink-secondary)] md:hidden">
              Jump between the shopper, picker, rider and admin views.
            </p>
          </div>
          <Pressable
            onClick={onClose}
            aria-label="Close role switcher"
            className="flex h-11 w-11 shrink-0 items-center justify-center rounded-full bg-[var(--surface-3)] cursor-pointer"
          >
            <X className="h-4 w-4" />
          </Pressable>
        </div>

        <div className="min-h-0 flex-1 space-y-4 overflow-y-auto overflow-x-hidden overscroll-contain px-5 pb-[calc(1.25rem+env(safe-area-inset-bottom))] md:px-6 md:pb-6">
          {err && (
            <div
              role="alert"
              className="rounded-[12px] bg-[var(--flyck-danger-soft)] p-3 text-xs font-medium text-[var(--flyck-danger)]"
            >
              {err}
            </div>
          )}

          {!DEMO_ENABLED ? (
            <p className="text-sm text-[var(--ink-secondary)]">
              Quick role switching is disabled in production builds. Sign out and sign in with an authorized account.
            </p>
          ) : (
            <div className="grid gap-2.5">
              {COCKPIT_ROLES.map((item) => {
                const Icon = item.icon;
                const active = auth?.role === item.role;
                const loading = switchingEmail === item.email;
                return (
                  <Pressable
                    key={item.role}
                    disabled={switchingEmail !== null}
                    onClick={() => void switchRole(item.email, item.title)}
                    className={`min-h-[44px] w-full min-w-0 rounded-[16px] p-4 text-left cursor-pointer disabled:opacity-60 ${
                      active ? "bg-[var(--flyck-accent-soft)]" : "bg-[var(--surface-3)]"
                    }`}
                  >
                    <span className="flex items-center justify-between gap-3">
                      <span className="flex min-w-0 items-center gap-3">
                        <Icon className="h-5 w-5 shrink-0 text-[var(--flyck-accent-text)]" />
                        <span className="min-w-0">
                          <span className="block truncate text-sm font-semibold">{item.title}</span>
                          <span className="block truncate font-mono text-[11px] text-[var(--ink-secondary)]">
                            {item.email}
                          </span>
                        </span>
                      </span>
                      {loading ? (
                        <Loader2 className="h-4 w-4 shrink-0 animate-spin text-[var(--flyck-accent-text)]" />
                      ) : active ? (
                        <span className="shrink-0 whitespace-nowrap text-xs font-semibold text-[var(--flyck-accent-text)]">
                          Current
                        </span>
                      ) : (
                        <ArrowRight className="h-4 w-4 shrink-0 text-[var(--ink-secondary)]" />
                      )}
                    </span>
                    <span className="mt-2 block text-xs leading-relaxed text-[var(--ink-secondary)]">
                      {item.desc}
                    </span>
                  </Pressable>
                );
              })}
            </div>
          )}
        </div>
      </div>
    </GenieDialog>
  );
}

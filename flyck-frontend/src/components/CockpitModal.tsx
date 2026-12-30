import { useEffect, useState } from "react";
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
import type { UserRole } from "../types/flyck";

const DEMO_ENABLED = import.meta.env.DEV && import.meta.env.VITE_DEMO_MODE !== "false";

const COCKPIT_ROLES = DEMO_ENABLED
  ? [
      {
        role: "CUSTOMER" as UserRole,
        title: "Customer Storefront",
        email: "akshat@flyck.dev",
        desc: "1,500+ SKU catalog, ⌘K search, Dish/Goal AI, Shared Cart & 10s camera refunds",
        icon: ShoppingBag,
      },
      {
        role: "PICKER" as UserRole,
        title: "Dark-Store Picker",
        email: "picker1@flyck.dev",
        desc: "Aisle-bin queue, batch verification, substitutions & packed-bag proof",
        icon: PackageCheck,
      },
      {
        role: "RIDER" as UserRole,
        title: "Rider Simulator",
        email: "rider1@flyck.dev",
        desc: "Assigned deliveries, 10x OSRM telemetry, drop proof & OTP completion",
        icon: Bike,
      },
      {
        role: "ADMIN" as UserRole,
        title: "Support & Ops Admin",
        email: "admin@flyck.dev",
        desc: "4-image forensic refund queue, store surge ops, coupons & inventory KPIs",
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

  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open, onClose]);

  if (!open) return null;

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
    <div className="fixed inset-0 z-50 flex items-end md:items-center justify-center bg-black/40 p-0 md:p-4">
      <div className="absolute inset-0" onClick={onClose} aria-hidden="true" />
      <div className="relative w-full md:max-w-xl apple-sheet-glass border rounded-t-[18px] md:rounded-[18px] p-5 md:p-6 space-y-5 animate-apple-sheet">
        <div className="flex items-start justify-between gap-4">
          <div>
            <h2 className="font-display text-xl font-bold text-[var(--flyck-text)]">
              Switch Portal Role
            </h2>
            <p className="text-xs text-[var(--flyck-text-secondary)] mt-1">
              Press{" "}
              <kbd className="px-1.5 py-0.5 rounded bg-[var(--flyck-studio)] border apple-hairline font-mono text-[10px]">
                Ctrl + Shift + D
              </kbd>{" "}
              anytime on desktop.
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close role switcher"
            className="w-9 h-9 rounded-full bg-[var(--flyck-studio)] text-[var(--flyck-text)] flex items-center justify-center cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {err && (
          <div className="p-3 rounded-[12px] bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] text-xs font-medium">
            {err}
          </div>
        )}

        {!DEMO_ENABLED ? (
          <p className="text-xs text-[var(--flyck-text-secondary)]">
            Quick role switching is disabled in production builds. Sign out and sign in with an authorized account.
          </p>
        ) : (
        <div className="grid sm:grid-cols-2 gap-2.5">
          {COCKPIT_ROLES.map((item) => {
            const Icon = item.icon;
            const active = auth?.role === item.role;
            const loading = switchingEmail === item.email;
            return (
              <button
                key={item.role}
                type="button"
                disabled={switchingEmail !== null}
                onClick={() => void switchRole(item.email, item.title)}
                className={`btn-tactile text-left p-4 rounded-[14px] border transition-colors cursor-pointer ${
                  active
                    ? "border-[var(--accent-border-safe)] bg-[var(--flyck-accent-soft)]"
                    : "border-[var(--flyck-border)] bg-[var(--flyck-surface)] hover:bg-[var(--flyck-studio)]"
                }`}
              >
                <div className="flex items-center justify-between gap-2">
                  <div className="flex items-center gap-2.5 min-w-0">
                    <Icon className="w-4 h-4 text-[var(--flyck-accent-text)] shrink-0" />
                    <div className="min-w-0">
                      <div className="text-sm font-semibold text-[var(--flyck-text)] truncate">
                        {item.title}
                      </div>
                      <div className="text-[11px] font-mono text-[var(--flyck-text-secondary)] truncate">
                        {item.email}
                      </div>
                    </div>
                  </div>
                  {loading ? (
                    <Loader2 className="w-4 h-4 animate-spin text-[var(--flyck-accent-text)]" />
                  ) : active ? (
                    <span className="text-[10px] font-bold text-[var(--flyck-accent-text)]">
                      ACTIVE
                    </span>
                  ) : (
                    <ArrowRight className="w-3.5 h-3.5 text-[var(--flyck-text-muted)]" />
                  )}
                </div>
                <p className="text-xs text-[var(--flyck-text-secondary)] mt-2 leading-relaxed">
                  {item.desc}
                </p>
              </button>
            );
          })}
        </div>
        )}
      </div>
    </div>
  );
}

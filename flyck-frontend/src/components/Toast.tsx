import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type ReactNode,
} from "react";
import { AnimatePresence, motion } from "motion/react";
import { AlertCircle, Info, X, Undo2 } from "lucide-react";
import CheckmarkDraw from "./ui/CheckmarkDraw";
import { dur, ease, spring } from "../motion";

type ToastVariant = "success" | "error" | "info";

interface ToastOptions {
  actionLabel?: string;
  onAction?: () => void;
  durationMs?: number;
}

interface ToastItem {
  id: number;
  message: string;
  variant: ToastVariant;
  actionLabel?: string;
  onAction?: () => void;
  durationMs: number;
}

interface ToastContextValue {
  showToast: (
    message: string,
    variant?: ToastVariant,
    options?: ToastOptions,
  ) => void;
}

const ToastContext = createContext<ToastContextValue | null>(null);

function ToastBanner({
  toast,
  onDismiss,
}: {
  toast: ToastItem;
  onDismiss: (id: number) => void;
}) {
  useEffect(() => {
    const timer = window.setTimeout(() => onDismiss(toast.id), toast.durationMs);
    return () => window.clearTimeout(timer);
  }, [toast.id, toast.durationMs, onDismiss]);

  const icon =
    toast.variant === "error" ? (
      <AlertCircle className="w-4 h-4 shrink-0 text-[var(--status-danger)]" />
    ) : toast.variant === "info" ? (
      <Info className="w-4 h-4 shrink-0 text-[var(--ink-secondary)]" />
    ) : (
      <CheckmarkDraw
        checked={true}
        size={18}
        strokeWidth={2}
        color="var(--status-success)"
        className="shrink-0"
      />
    );

  return (
    <motion.div
      layout
      role="status"
      initial={{ opacity: 0, y: -14, scale: 0.96 }}
      animate={{ opacity: 1, y: 0, scale: 1 }}
      exit={{ opacity: 0, y: -8, scale: 0.98, transition: { duration: dur.fast, ease: ease.out } }}
      transition={spring.smooth}
      style={{ boxShadow: "var(--rim), var(--shadow-popover)" }}
      className="pointer-events-auto flex w-full items-center justify-between gap-3 rounded-[16px] bg-[var(--surface-2)] py-2 pl-4 pr-2 text-[13px] font-medium text-[var(--ink-primary)]"
    >
      <div className="flex min-w-0 items-center gap-2.5">
        {icon}
        <span className="truncate">{toast.message}</span>
      </div>

      <div className="flex shrink-0 items-center gap-1">
        {toast.actionLabel && toast.onAction && (
          <button
            type="button"
            onClick={() => {
              toast.onAction?.();
              onDismiss(toast.id);
            }}
            className="btn-tactile inline-flex h-9 cursor-pointer items-center gap-1.5 whitespace-nowrap rounded-full bg-[var(--brand-soft)] px-3.5 text-xs font-semibold text-[var(--brand-ink)]"
          >
            <Undo2 className="h-3.5 w-3.5" />
            {toast.actionLabel}
          </button>
        )}
        <button
          type="button"
          aria-label="Dismiss notification"
          onClick={() => onDismiss(toast.id)}
          className="flex h-9 w-9 cursor-pointer items-center justify-center rounded-full text-[var(--ink-muted)] transition-colors hover:bg-[var(--surface-3)] hover:text-[var(--ink-primary)]"
        >
          <X className="h-4 w-4" />
        </button>
      </div>
    </motion.div>
  );
}

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<ToastItem[]>([]);
  const counter = useRef(0);

  const dismissToast = useCallback((id: number) => {
    setToasts((prev) => prev.filter((t) => t.id !== id));
  }, []);

  const showToast = useCallback(
    (
      message: string,
      variant: ToastVariant = "success",
      options?: ToastOptions,
    ) => {
      counter.current += 1;
      const id = counter.current;
      setToasts((prev) => [
        ...prev.slice(-2),
        {
          id,
          message,
          variant,
          actionLabel: options?.actionLabel,
          onAction: options?.onAction,
          durationMs: options?.durationMs ?? (options?.actionLabel ? 4600 : 2800),
        },
      ]);
    },
    [],
  );

  return (
    <ToastContext.Provider value={{ showToast }}>
      {children}
      {/* Top-centre, below the navbar: never covers the sticky cart CTA or the mobile bottom bar. */}
      <div
        aria-live="polite"
        aria-atomic="true"
        className="pointer-events-none fixed inset-x-0 top-16 z-[70] flex flex-col items-center gap-2 px-4"
      >
        <div className="flex w-full max-w-sm flex-col gap-2">
          <AnimatePresence initial={false}>
            {toasts.map((toast) => (
              <ToastBanner key={toast.id} toast={toast} onDismiss={dismissToast} />
            ))}
          </AnimatePresence>
        </div>
      </div>
    </ToastContext.Provider>
  );
}

// eslint-disable-next-line react-refresh/only-export-components
export function useToast(): ToastContextValue {
  const ctx = useContext(ToastContext);
  if (!ctx) {
    throw new Error("useToast must be used inside ToastProvider");
  }
  return ctx;
}

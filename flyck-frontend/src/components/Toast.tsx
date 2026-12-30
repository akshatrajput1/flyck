import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useState,
  type ReactNode,
} from "react";
import { AlertCircle, Info, X, Undo2 } from "lucide-react";
import CheckmarkDraw from "./ui/CheckmarkDraw";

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
  exiting: boolean;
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
  const [barStarted, setBarStarted] = useState(false);

  useEffect(() => {
    const startFrame = window.requestAnimationFrame(() => setBarStarted(true));
    const timer = window.setTimeout(() => {
      onDismiss(toast.id);
    }, toast.durationMs);
    return () => {
      window.cancelAnimationFrame(startFrame);
      window.clearTimeout(timer);
    };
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

  const barColor =
    toast.variant === "error"
      ? "bg-[var(--status-danger)]"
      : toast.actionLabel
        ? "bg-[var(--accent)]"
        : "bg-[var(--ink-muted)]";

  return (
    <div
      role="status"
      className={`pointer-events-auto relative overflow-hidden flex items-center justify-between gap-3 px-4 py-3 rounded-[16px] apple-sheet-glass border text-xs font-medium text-[var(--ink-primary)] ${
        toast.exiting ? "animate-flyck-exit" : "animate-flyck-enter"
      }`}
    >
      <div className="flex items-center gap-2 min-w-0">
        {icon}
        <span className="truncate">{toast.message}</span>
      </div>

      <div className="flex items-center gap-2 shrink-0">
        {toast.actionLabel && toast.onAction && (
          <button
            type="button"
            onClick={() => {
              toast.onAction?.();
              onDismiss(toast.id);
            }}
            className="btn-tactile h-7 px-3 rounded-full bg-[var(--accent)] text-[var(--accent-ink)] text-[11px] font-bold inline-flex items-center gap-1 cursor-pointer"
          >
            <Undo2 className="w-3 h-3" />
            {toast.actionLabel}
          </button>
        )}
        <button
          type="button"
          aria-label="Dismiss notification"
          onClick={() => onDismiss(toast.id)}
          className="w-7 h-7 rounded-full flex items-center justify-center text-[var(--ink-muted)] hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] transition-colors cursor-pointer"
        >
          <X className="w-3.5 h-3.5" />
        </button>
      </div>

      {/* Subtle depleting progress bar */}
      <div
        aria-hidden="true"
        className={`absolute bottom-0 left-0 right-0 h-[2px] origin-left ${barColor}`}
        style={{
          transform: barStarted ? "scaleX(0)" : "scaleX(1)",
          transition: `transform ${toast.durationMs}ms linear`,
          opacity: 0.7,
        }}
      />
    </div>
  );
}

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<ToastItem[]>([]);

  const dismissToast = useCallback((id: number) => {
    setToasts((prev) =>
      prev.map((t) => (t.id === id ? { ...t, exiting: true } : t)),
    );
    window.setTimeout(() => {
      setToasts((prev) => prev.filter((t) => t.id !== id));
    }, 180);
  }, []);

  const showToast = useCallback(
    (
      message: string,
      variant: ToastVariant = "success",
      options?: ToastOptions,
    ) => {
      const id = Date.now() + Math.floor(Math.random() * 1000);
      setToasts((prev) => [
        ...prev.slice(-2),
        {
          id,
          message,
          variant,
          exiting: false,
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
      <div
        aria-live="polite"
        aria-atomic="true"
        className="fixed top-16 right-4 sm:top-auto sm:bottom-6 sm:right-6 z-[70] flex flex-col gap-2 max-w-sm w-[calc(100vw-32px)] pointer-events-none"
      >
        {toasts.map((toast) => (
          <ToastBanner key={toast.id} toast={toast} onDismiss={dismissToast} />
        ))}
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

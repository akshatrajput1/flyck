import {
  useCallback,
  useEffect,
  useRef,
  useState,
  type KeyboardEvent,
  type ReactNode,
} from "react";
import CheckmarkDraw from "./CheckmarkDraw";

interface HoldToConfirmButtonProps {
  onConfirm: () => void;
  durationMs?: number;
  disabled?: boolean;
  label: string;
  holdingLabel?: string;
  confirmedLabel?: string;
  icon?: ReactNode;
  variant?: "danger" | "neutral";
  className?: string;
}

/**
 * Press-and-hold destructive/irreversible confirmation control.
 * Fills progressively while pressed, retracts smoothly if released early,
 * and supports pointer + keyboard Space/Enter hold.
 */
export default function HoldToConfirmButton({
  onConfirm,
  durationMs = 900,
  disabled = false,
  label,
  holdingLabel = "Keep holding…",
  confirmedLabel = "Confirmed",
  icon,
  variant = "danger",
  className = "",
}: HoldToConfirmButtonProps) {
  const [progress, setProgress] = useState(0);
  const [holding, setHolding] = useState(false);
  const [confirmed, setConfirmed] = useState(false);
  const progressRef = useRef(0);
  const rafRef = useRef<number | null>(null);
  const lastTimeRef = useRef<number>(0);
  const activeRef = useRef(false);

  const stopRaf = useCallback(() => {
    if (rafRef.current !== null) {
      window.cancelAnimationFrame(rafRef.current);
      rafRef.current = null;
    }
  }, []);

  const tickRef = useRef<(now: number) => void>(() => {});

  const tick = useCallback(
    (now: number) => {
      const dt = Math.max(0, now - lastTimeRef.current);
      lastTimeRef.current = now;
      if (activeRef.current) {
        const next = Math.min(1, progressRef.current + dt / durationMs);
        progressRef.current = next;
        setProgress(next);
        if (next >= 1) {
          activeRef.current = false;
          setHolding(false);
          setConfirmed(true);
          onConfirm();
          window.setTimeout(() => {
            setConfirmed(false);
            progressRef.current = 0;
            setProgress(0);
          }, 900);
          rafRef.current = null;
          return;
        }
        rafRef.current = window.requestAnimationFrame((t) => tickRef.current(t));
      } else {
        // Smooth interruptible retract on early release
        const next = Math.max(0, progressRef.current - dt / 260);
        progressRef.current = next;
        setProgress(next);
        if (next > 0) {
          rafRef.current = window.requestAnimationFrame((t) => tickRef.current(t));
        } else {
          rafRef.current = null;
        }
      }
    },
    [durationMs, onConfirm],
  );

  useEffect(() => {
    tickRef.current = tick;
  }, [tick]);

  const startHold = useCallback(() => {
    if (disabled || confirmed || activeRef.current) return;
    activeRef.current = true;
    setHolding(true);
    lastTimeRef.current = performance.now();
    stopRaf();
    rafRef.current = window.requestAnimationFrame(tick);
  }, [disabled, confirmed, stopRaf, tick]);

  const cancelHold = useCallback(() => {
    if (!activeRef.current) return;
    activeRef.current = false;
    setHolding(false);
    lastTimeRef.current = performance.now();
    stopRaf();
    rafRef.current = window.requestAnimationFrame(tick);
  }, [stopRaf, tick]);

  useEffect(() => stopRaf, [stopRaf]);

  const onKeyDown = (e: KeyboardEvent<HTMLButtonElement>) => {
    if ((e.key === " " || e.key === "Enter") && !e.repeat) {
      e.preventDefault();
      startHold();
    }
  };

  const onKeyUp = (e: KeyboardEvent<HTMLButtonElement>) => {
    if (e.key === " " || e.key === "Enter") {
      e.preventDefault();
      cancelHold();
    }
  };

  const baseTone =
    variant === "danger"
      ? "bg-[var(--status-danger-soft)] text-[var(--status-danger)] border-[var(--status-danger)]/25"
      : "bg-[var(--surface-3)] text-[var(--ink-primary)] border-[var(--border-strong)]";

  const fillTone =
    variant === "danger"
      ? "bg-[var(--status-danger)]/25"
      : "bg-[var(--accent)]/45";

  return (
    <button
      type="button"
      disabled={disabled}
      onPointerDown={startHold}
      onPointerUp={cancelHold}
      onPointerLeave={cancelHold}
      onPointerCancel={cancelHold}
      onKeyDown={onKeyDown}
      onKeyUp={onKeyUp}
      aria-label={`${label}. Press and hold to confirm.`}
      aria-pressed={holding}
      className={`relative overflow-hidden select-none touch-none btn-tactile border rounded-full inline-flex items-center justify-center gap-1.5 text-xs font-semibold cursor-pointer disabled:opacity-40 ${baseTone} ${className}`}
    >
      <span
        aria-hidden="true"
        className={`absolute inset-y-0 left-0 pointer-events-none ${fillTone}`}
        style={{
          width: "100%",
          transform: `scaleX(${progress})`,
          transformOrigin: "left center",
        }}
      />
      <span className="relative z-10 inline-flex items-center gap-1.5">
        {confirmed ? (
          <CheckmarkDraw checked={true} size={14} strokeWidth={2.2} />
        ) : (
          icon
        )}
        <span>
          {confirmed ? confirmedLabel : holding ? holdingLabel : label}
        </span>
      </span>
    </button>
  );
}

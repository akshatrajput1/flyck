import { useEffect, useMemo, useRef } from "react";
import { animate, useMotionValue, useReducedMotion } from "motion/react";
import { dur, ease } from "./tokens";
import { formatINR, formatNumber } from "../lib/format";

interface CountUpProps {
  value: number;
  /** "inr" renders ₹ with Indian grouping; "number" renders a plain grouped number. */
  kind?: "inr" | "number";
  /** Fixed decimals. Omit for rupees to show paise only when the target has them. */
  decimals?: number;
  prefix?: string;
  suffix?: string;
  className?: string;
}

/**
 * Animated total or count (380 ms, ease-out). A new value restarts from whatever is on
 * screen, so rapid taps never jump. The text node is updated directly from the motion
 * value, so counting causes no React re-renders. The final value is also in a
 * screen-reader-only span, which is updated immediately.
 */
export default function CountUp({
  value,
  kind = "number",
  decimals,
  prefix = "",
  suffix = "",
  className = "",
}: CountUpProps) {
  const reduced = useReducedMotion();
  const textRef = useRef<HTMLSpanElement>(null);
  const motionValue = useMotionValue(value);

  // Decimals are fixed from the target value, so the text does not flip between
  // "₹1,204" and "₹1,203.50" while it counts.
  const resolvedDecimals: number =
    decimals ?? (kind === "inr" && Math.round(value * 100) % 100 !== 0 ? 2 : 0);

  const format = useMemo(
    () => (n: number) =>
      `${prefix}${
        kind === "inr"
          ? formatINR(n, resolvedDecimals === 0 ? 0 : 2)
          : formatNumber(n, resolvedDecimals)
      }${suffix}`,
    [kind, resolvedDecimals, prefix, suffix],
  );

  useEffect(() => {
    const node = textRef.current;
    if (!node) return;
    const unsubscribe = motionValue.on("change", (latest) => {
      node.textContent = format(latest);
    });
    return unsubscribe;
  }, [motionValue, format]);

  useEffect(() => {
    if (reduced) {
      motionValue.set(value);
      return;
    }
    const controls = animate(motionValue, value, { duration: dur.count, ease: ease.out });
    return () => controls.stop();
  }, [value, reduced, motionValue]);

  return (
    <span className={`num ${className}`}>
      <span ref={textRef} aria-hidden="true">
        {format(value)}
      </span>
      <span className="sr-only">{format(value)}</span>
    </span>
  );
}

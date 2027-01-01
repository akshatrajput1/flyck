import { useRef, type PointerEvent as ReactPointerEvent, type ReactNode } from "react";
import { motion, useMotionValue, useReducedMotion, useSpring } from "motion/react";
import { canHover, MAGNETIC_MAX_PX, spring } from "./tokens";

interface MagneticProps {
  children: ReactNode;
  className?: string;
  /** Maximum lean in pixels. Capped at 4. */
  strength?: number;
}

/**
 * Leans its child a few pixels toward the pointer. Meant for main CTAs only.
 * Does nothing on touch devices, for coarse pointers, or with reduced motion.
 * The hit area is a static outer box, so the moving child never chases the pointer.
 */
export default function Magnetic({ children, className, strength = MAGNETIC_MAX_PX }: MagneticProps) {
  const outerRef = useRef<HTMLSpanElement>(null);
  const reduced = useReducedMotion();
  const x = useMotionValue(0);
  const y = useMotionValue(0);
  const springX = useSpring(x, spring.snap);
  const springY = useSpring(y, spring.snap);
  const max = Math.min(strength, MAGNETIC_MAX_PX);

  const onPointerMove = (event: ReactPointerEvent<HTMLSpanElement>) => {
    if (reduced || !canHover() || !outerRef.current) return;
    const rect = outerRef.current.getBoundingClientRect();
    const nx = ((event.clientX - rect.left) / rect.width - 0.5) * 2;
    const ny = ((event.clientY - rect.top) / rect.height - 0.5) * 2;
    x.set(Math.max(-1, Math.min(1, nx)) * max);
    y.set(Math.max(-1, Math.min(1, ny)) * max);
  };

  const reset = () => {
    x.set(0);
    y.set(0);
  };

  return (
    <span
      ref={outerRef}
      className={`inline-flex ${className ?? ""}`}
      onPointerMove={onPointerMove}
      onPointerLeave={reset}
      onPointerCancel={reset}
    >
      <motion.span className="inline-flex" style={{ x: springX, y: springY }}>
        {children}
      </motion.span>
    </span>
  );
}

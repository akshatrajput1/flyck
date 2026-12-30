import type { ReactNode } from "react";

interface MorphIconProps {
  active: boolean;
  iconA: ReactNode;
  iconB: ReactNode;
  size?: number;
  className?: string;
}

/**
 * Smooth synchronized rotate + scale + crossfade morph between two paired icons
 * (e.g., Sun <-> Moon, Copy <-> Check, Eye <-> EyeOff, Heart outline <-> filled).
 */
export default function MorphIcon({
  active,
  iconA,
  iconB,
  size = 16,
  className = "",
}: MorphIconProps) {
  return (
    <span
      className={`relative inline-flex items-center justify-center shrink-0 ${className}`}
      style={{ width: size, height: size }}
      aria-hidden="true"
    >
      <span
        className="absolute inset-0 inline-flex items-center justify-center"
        style={{
          opacity: active ? 0 : 1,
          transform: active ? "rotate(-45deg) scale(0.6)" : "rotate(0deg) scale(1)",
          transition:
            "opacity 180ms cubic-bezier(0.22, 1, 0.36, 1), transform 240ms cubic-bezier(0.34, 1.36, 0.64, 1)",
        }}
      >
        {iconA}
      </span>
      <span
        className="absolute inset-0 inline-flex items-center justify-center"
        style={{
          opacity: active ? 1 : 0,
          transform: active ? "rotate(0deg) scale(1)" : "rotate(45deg) scale(0.6)",
          transition:
            "opacity 180ms cubic-bezier(0.22, 1, 0.36, 1), transform 240ms cubic-bezier(0.34, 1.36, 0.64, 1)",
        }}
      >
        {iconB}
      </span>
    </span>
  );
}

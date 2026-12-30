import type { CSSProperties } from "react";

interface CheckmarkDrawProps {
  checked?: boolean;
  size?: number;
  strokeWidth?: number;
  color?: string;
  className?: string;
  ariaLabel?: string;
}

/**
 * Reusable animated checkmark: draws and closes the circular ring first,
 * then traces the checkmark stroke inside it using SVG pathLength.
 */
export default function CheckmarkDraw({
  checked = true,
  size = 20,
  strokeWidth = 2,
  color = "currentColor",
  className = "",
  ariaLabel,
}: CheckmarkDrawProps) {
  const circleStyle: CSSProperties = {
    strokeDasharray: 1,
    strokeDashoffset: checked ? 0 : 1,
    transition: "stroke-dashoffset 280ms cubic-bezier(0.22, 1, 0.36, 1)",
  };
  const tickStyle: CSSProperties = {
    strokeDasharray: 1,
    strokeDashoffset: checked ? 0 : 1,
    transition: checked
      ? "stroke-dashoffset 220ms cubic-bezier(0.22, 1, 0.36, 1) 180ms"
      : "stroke-dashoffset 120ms ease-out",
  };

  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      className={className}
      role={ariaLabel ? "img" : undefined}
      aria-label={ariaLabel}
      aria-hidden={ariaLabel ? undefined : true}
    >
      <circle
        cx="12"
        cy="12"
        r="9.5"
        stroke={color}
        strokeOpacity={checked ? 0.28 : 0.22}
        strokeWidth={strokeWidth}
      />
      <circle
        cx="12"
        cy="12"
        r="9.5"
        stroke={color}
        strokeWidth={strokeWidth}
        strokeLinecap="round"
        pathLength={1}
        transform="rotate(-90 12 12)"
        style={circleStyle}
      />
      <path
        d="M8.2 12.4L10.9 15.1L16.2 9.4"
        stroke={color}
        strokeWidth={strokeWidth}
        strokeLinecap="round"
        strokeLinejoin="round"
        pathLength={1}
        style={tickStyle}
      />
    </svg>
  );
}

import type { HTMLAttributes, PointerEvent } from "react";
import { canHover } from "./tokens";

/**
 * Soft highlight that follows the pointer across a card or banner.
 * The position is written straight to CSS variables in the pointermove handler, so there is
 * no React state and no re-render. The glow itself is drawn by `.spotlight::after`
 * in index.css and only shows on hover-capable pointers.
 */
export default function Spotlight({
  className = "",
  onPointerMove,
  ...rest
}: HTMLAttributes<HTMLDivElement>) {
  const handlePointerMove = (event: PointerEvent<HTMLDivElement>) => {
    onPointerMove?.(event);
    if (!canHover()) return;
    const el = event.currentTarget;
    const rect = el.getBoundingClientRect();
    el.style.setProperty("--spot-x", `${event.clientX - rect.left}px`);
    el.style.setProperty("--spot-y", `${event.clientY - rect.top}px`);
  };

  return <div className={`spotlight ${className}`} onPointerMove={handlePointerMove} {...rest} />;
}

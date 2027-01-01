import type { HTMLAttributes, PointerEvent } from "react";
import { canHover } from "./tokens";

/**
 * Design-gallery only (/__design). Live app surfaces must not render a cursor-following glow.
 * The highlight is painted straight onto the element from the pointermove handler, so it
 * needs no stylesheet rule and no React state.
 */
export default function Spotlight({
  onPointerMove,
  onPointerLeave,
  ...rest
}: HTMLAttributes<HTMLDivElement>) {
  const handlePointerMove = (event: PointerEvent<HTMLDivElement>) => {
    onPointerMove?.(event);
    if (!canHover()) return;
    const el = event.currentTarget;
    const rect = el.getBoundingClientRect();
    el.style.backgroundImage = `radial-gradient(240px circle at ${event.clientX - rect.left}px ${
      event.clientY - rect.top
    }px, var(--spotlight), transparent 70%)`;
  };

  const handlePointerLeave = (event: PointerEvent<HTMLDivElement>) => {
    onPointerLeave?.(event);
    event.currentTarget.style.backgroundImage = "";
  };

  return <div onPointerMove={handlePointerMove} onPointerLeave={handlePointerLeave} {...rest} />;
}

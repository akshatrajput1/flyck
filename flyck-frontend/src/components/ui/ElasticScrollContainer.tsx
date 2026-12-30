import { useRef, useState, type PointerEvent, type ReactNode } from "react";

interface ElasticScrollContainerProps {
  axis?: "x" | "y";
  maxPullPx?: number;
  className?: string;
  children: ReactNode;
}

/**
 * Adds subtle rubber-band boundary resistance when dragging past scroll edges,
 * springing smoothly back to rest without hijacking normal scroll inertia.
 */
export default function ElasticScrollContainer({
  axis = "x",
  maxPullPx = 36,
  className = "",
  children,
}: ElasticScrollContainerProps) {
  const ref = useRef<HTMLDivElement | null>(null);
  const dragStartRef = useRef<number | null>(null);
  const [offset, setOffset] = useState(0);
  const [dragging, setDragging] = useState(false);

  const rubberBand = (delta: number) => {
    const sign = delta < 0 ? -1 : 1;
    const abs = Math.abs(delta);
    return sign * (maxPullPx * (1 - Math.exp(-abs / (maxPullPx * 2.4))));
  };

  const onPointerDown = (e: PointerEvent<HTMLDivElement>) => {
    // Only apply to touch/pen drags so desktop mouse selection & scroll wheels stay native
    if (e.pointerType === "mouse") return;
    dragStartRef.current = axis === "x" ? e.clientX : e.clientY;
    setDragging(true);
  };

  const onPointerMove = (e: PointerEvent<HTMLDivElement>) => {
    if (dragStartRef.current === null || !ref.current) return;
    const el = ref.current;
    const pos = axis === "x" ? e.clientX : e.clientY;
    const delta = pos - dragStartRef.current;

    const atStart = axis === "x" ? el.scrollLeft <= 1 : el.scrollTop <= 1;
    const atEnd =
      axis === "x"
        ? el.scrollLeft + el.clientWidth >= el.scrollWidth - 1
        : el.scrollTop + el.clientHeight >= el.scrollHeight - 1;

    if ((atStart && delta > 0) || (atEnd && delta < 0)) {
      setOffset(rubberBand(delta));
    } else if (offset !== 0) {
      setOffset(0);
    }
  };

  const endDrag = () => {
    dragStartRef.current = null;
    setDragging(false);
    setOffset(0);
  };

  const transform =
    axis === "x" ? `translateX(${offset}px)` : `translateY(${offset}px)`;

  return (
    <div
      ref={ref}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={endDrag}
      onPointerCancel={endDrag}
      onPointerLeave={endDrag}
      className={className}
      style={{
        transform,
        transition: dragging
          ? "none"
          : "transform 360ms cubic-bezier(0.22, 1, 0.36, 1)",
        willChange: offset !== 0 ? "transform" : undefined,
      }}
    >
      {children}
    </div>
  );
}

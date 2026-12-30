import { useLayoutEffect, useRef } from "react";

/**
 * Lightweight, interruptible FLIP (First-Last-Invert-Play) hook that smoothly animates
 * sibling cards/rows when sorting or filtering changes their positions.
 */
export function useFlipList<T extends HTMLElement>(dependencyKey: string) {
  const containerRef = useRef<T | null>(null);
  const prevRectsRef = useRef<Map<string, DOMRect>>(new Map());

  useLayoutEffect(() => {
    const container = containerRef.current;
    if (!container) return;

    const prefersReduced =
      typeof window !== "undefined" &&
      window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;

    const nodes = Array.from(
      container.querySelectorAll<HTMLElement>("[data-flip-key]"),
    );
    const nextRects = new Map<string, DOMRect>();

    nodes.forEach((node) => {
      const key = node.dataset.flipKey;
      if (!key) return;
      const rect = node.getBoundingClientRect();
      nextRects.set(key, rect);

      if (prefersReduced) return;

      const prev = prevRectsRef.current.get(key);
      if (prev) {
        const dx = prev.left - rect.left;
        const dy = prev.top - rect.top;
        if (Math.abs(dx) > 1 || Math.abs(dy) > 1) {
          node.animate(
            [
              { transform: `translate3d(${dx}px, ${dy}px, 0)` },
              { transform: "translate3d(0, 0, 0)" },
            ],
            {
              duration: 300,
              easing: "cubic-bezier(0.22, 1, 0.36, 1)",
            },
          );
        }
      } else {
        node.animate(
          [
            { opacity: 0, transform: "scale(0.96) translate3d(0, 8px, 0)" },
            { opacity: 1, transform: "scale(1) translate3d(0, 0, 0)" },
          ],
          {
            duration: 240,
            easing: "cubic-bezier(0.22, 1, 0.36, 1)",
          },
        );
      }
    });

    prevRectsRef.current = nextRects;
  }, [dependencyKey]);

  return containerRef;
}

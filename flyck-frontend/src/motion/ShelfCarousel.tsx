import { useCallback, useEffect, useRef, useState, type ReactNode } from "react";
import { ChevronLeft, ChevronRight } from "lucide-react";
import Pressable from "./Pressable";
import { prefersReducedMotion } from "./tokens";

interface ShelfCarouselProps {
  /** Shelf name, used in the arrow labels ("Scroll Fresh Harvest left"). */
  label: string;
  children: ReactNode;
  className?: string;
}

const EDGE_TOLERANCE_PX = 2;

/**
 * Horizontal product shelf. Touch keeps native swipe with proximity snap. Desktop with a fine
 * pointer also gets circular arrows on the outer edges that page about 80% of the width.
 * Arrows and edge fades follow the real scroll position, so they disappear at either end.
 */
export default function ShelfCarousel({ label, children, className = "" }: ShelfCarouselProps) {
  const trackRef = useRef<HTMLDivElement>(null);
  const contentRef = useRef<HTMLDivElement>(null);
  const [canScrollLeft, setCanScrollLeft] = useState(false);
  const [canScrollRight, setCanScrollRight] = useState(false);

  const measure = useCallback(() => {
    const el = trackRef.current;
    if (!el) return;
    setCanScrollLeft(el.scrollLeft > EDGE_TOLERANCE_PX);
    setCanScrollRight(el.scrollLeft + el.clientWidth < el.scrollWidth - EDGE_TOLERANCE_PX);
  }, []);

  useEffect(() => {
    const el = trackRef.current;
    if (!el) return;

    let frame = 0;
    const onScroll = () => {
      if (frame) return;
      frame = requestAnimationFrame(() => {
        frame = 0;
        measure();
      });
    };

    el.addEventListener("scroll", onScroll, { passive: true });
    const observer = new ResizeObserver(onScroll);
    observer.observe(el);
    if (contentRef.current) observer.observe(contentRef.current);
    measure();

    return () => {
      el.removeEventListener("scroll", onScroll);
      observer.disconnect();
      if (frame) cancelAnimationFrame(frame);
    };
  }, [measure]);

  const page = (direction: -1 | 1) => {
    const el = trackRef.current;
    if (!el) return;
    el.scrollBy({
      left: direction * el.clientWidth * 0.8,
      behavior: prefersReducedMotion() ? "auto" : "smooth",
    });
  };

  return (
    <div className={`relative ${className}`}>
      <div ref={trackRef} className="shelf-track">
        <div ref={contentRef} className="flex w-max min-w-full gap-3 pb-2">
          {children}
        </div>
      </div>

      <div className="shelf-fade" data-side="left" style={{ opacity: canScrollLeft ? 1 : 0 }} aria-hidden="true" />
      <div className="shelf-fade" data-side="right" style={{ opacity: canScrollRight ? 1 : 0 }} aria-hidden="true" />

      <div className="shelf-arrow" data-side="left" data-hidden={!canScrollLeft} aria-hidden={!canScrollLeft}>
        <Pressable
          aria-label={`Scroll ${label} left`}
          tabIndex={canScrollLeft ? 0 : -1}
          onClick={() => page(-1)}
          className="shelf-arrow-btn"
        >
          <ChevronLeft className="w-5 h-5" strokeWidth={2} />
        </Pressable>
      </div>
      <div className="shelf-arrow" data-side="right" data-hidden={!canScrollRight} aria-hidden={!canScrollRight}>
        <Pressable
          aria-label={`Scroll ${label} right`}
          tabIndex={canScrollRight ? 0 : -1}
          onClick={() => page(1)}
          className="shelf-arrow-btn"
        >
          <ChevronRight className="w-5 h-5" strokeWidth={2} />
        </Pressable>
      </div>
    </div>
  );
}

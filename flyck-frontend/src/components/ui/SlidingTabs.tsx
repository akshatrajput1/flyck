import { useEffect, useLayoutEffect, useRef, useState } from "react";

export interface SlidingTabItem<T extends string> {
  id: T;
  label: string;
  badge?: number | string;
}

interface SlidingTabsProps<T extends string> {
  items: SlidingTabItem<T>[];
  activeId: T;
  onChange: (id: T) => void;
  ariaLabel: string;
  variant?: "pill" | "underline";
  fullWidth?: boolean;
  className?: string;
}

/**
 * Shared sliding highlight indicator for segmented controls, nav tabs,
 * and filter bars. Uses measured offsetLeft/offsetWidth with interruptible transforms.
 */
export default function SlidingTabs<T extends string>({
  items,
  activeId,
  onChange,
  ariaLabel,
  variant = "pill",
  fullWidth = false,
  className = "",
}: SlidingTabsProps<T>) {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const btnRefs = useRef<Record<string, HTMLButtonElement | null>>({});
  const [indicator, setIndicator] = useState<{ left: number; width: number; ready: boolean }>({
    left: 0,
    width: 0,
    ready: false,
  });

  const measure = () => {
    const activeBtn = btnRefs.current[activeId];
    const container = containerRef.current;
    if (!activeBtn || !container) return;
    setIndicator({
      left: activeBtn.offsetLeft,
      width: activeBtn.offsetWidth,
      ready: true,
    });
  };

  useLayoutEffect(() => {
    measure();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeId, items.length]);

  useEffect(() => {
    const container = containerRef.current;
    if (!container) return;
    const ro = new ResizeObserver(() => measure());
    ro.observe(container);
    return () => ro.disconnect();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeId]);

  const wrapperClasses =
    variant === "pill"
      ? `relative inline-flex items-center p-1 rounded-full bg-[var(--surface-3)] border border-[var(--border-subtle)] ${fullWidth ? "w-full" : ""}`
      : `relative inline-flex items-center gap-4 border-b border-[var(--border-subtle)] ${fullWidth ? "w-full" : ""}`;

  return (
    <div
      ref={containerRef}
      role="tablist"
      aria-label={ariaLabel}
      className={`${wrapperClasses} ${className}`}
    >
      {indicator.ready && (
        <span
          aria-hidden="true"
          className={
            variant === "pill"
              ? "absolute top-1 bottom-1 left-0 rounded-full bg-[var(--surface-2)] border border-[var(--border-subtle)] pointer-events-none"
              : "absolute bottom-0 left-0 h-[2px] rounded-full bg-[var(--accent)] pointer-events-none"
          }
          style={{
            width: `${indicator.width}px`,
            transform: `translateX(${indicator.left}px)`,
            transition:
              "transform 260ms cubic-bezier(0.22, 1, 0.36, 1), width 260ms cubic-bezier(0.22, 1, 0.36, 1)",
            boxShadow:
              variant === "pill" ? "0 1px 2px rgba(28,29,32,0.06)" : undefined,
          }}
        />
      )}

      {items.map((item) => {
        const active = item.id === activeId;
        return (
          <button
            key={item.id}
            ref={(el) => {
              btnRefs.current[item.id] = el;
            }}
            type="button"
            role="tab"
            aria-selected={active}
            onClick={() => onChange(item.id)}
            className={`relative z-10 inline-flex items-center justify-center gap-1.5 text-xs font-semibold whitespace-nowrap cursor-pointer transition-colors ${
              fullWidth ? "flex-1" : ""
            } ${
              variant === "pill" ? "h-8 px-3 rounded-full" : "pb-2.5 pt-1 px-1"
            } ${
              active
                ? "text-[var(--ink-primary)]"
                : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
            }`}
          >
            <span>{item.label}</span>
            {item.badge !== undefined && (
              <span className="text-[10px] tabular-nums opacity-70">
                {item.badge}
              </span>
            )}
          </button>
        );
      })}
    </div>
  );
}

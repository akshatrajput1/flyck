import { useId, type KeyboardEvent } from "react";
import { motion } from "motion/react";
import { spring } from "./tokens";

export interface SegmentedTab {
  id: string;
  label: string;
}

interface SegmentedTabsProps {
  tabs: SegmentedTab[];
  value: string;
  onChange: (id: string) => void;
  /** Accessible name of the tab group. */
  label: string;
  /** Stretch the group and give every tab an equal share. */
  fullWidth?: boolean;
  /** Prefix for tab/panel ids so panels can reference the tabs with aria-labelledby. */
  idPrefix?: string;
  className?: string;
}

/**
 * Pill-shaped tabs with one highlight that slides between them on the snap spring.
 * Arrow keys, Home and End move the selection.
 */
export default function SegmentedTabs({ tabs, value, onChange, label, fullWidth = false, idPrefix, className = "" }: SegmentedTabsProps) {
  const uid = useId();

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const index = tabs.findIndex((tab) => tab.id === value);
    let next: number;
    if (event.key === "ArrowRight") next = (index + 1) % tabs.length;
    else if (event.key === "ArrowLeft") next = (index - 1 + tabs.length) % tabs.length;
    else if (event.key === "Home") next = 0;
    else if (event.key === "End") next = tabs.length - 1;
    else return;
    event.preventDefault();
    onChange(tabs[next].id);
    const buttons = event.currentTarget.querySelectorAll<HTMLButtonElement>('[role="tab"]');
    buttons[next]?.focus();
  };

  return (
    <div
      role="tablist"
      aria-label={label}
      onKeyDown={onKeyDown}
      className={`relative rounded-full bg-[var(--surface-3)] p-[3px] ${fullWidth ? "flex w-full" : "inline-flex"} ${className}`}
    >
      {tabs.map((tab) => {
        const active = tab.id === value;
        return (
          <button
            key={tab.id}
            id={idPrefix ? `${idPrefix}-tab-${tab.id}` : undefined}
            aria-controls={idPrefix ? `${idPrefix}-panel-${tab.id}` : undefined}
            type="button"
            role="tab"
            aria-selected={active}
            tabIndex={active ? 0 : -1}
            onClick={() => onChange(tab.id)}
            className={`relative h-11 cursor-pointer rounded-full px-4 ${fullWidth ? "flex-1" : "shrink-0"} text-[13px] font-semibold whitespace-nowrap transition-colors ${
              active ? "text-[var(--ink-primary)]" : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
            }`}
          >
            {active && (
              <motion.span
                layoutId={`${uid}-highlight`}
                className="absolute inset-0 rounded-full bg-[var(--surface-1)] shadow-[var(--shadow-card)]"
                transition={spring.snap}
              />
            )}
            <span className="relative">{tab.label}</span>
          </button>
        );
      })}
    </div>
  );
}

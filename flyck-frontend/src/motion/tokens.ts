import type { Transition } from "motion/react";

/**
 * Motion tokens. Keep in sync with the CSS custom properties in styles/tokens.css.
 * Springs are physical (stiffness, damping, mass) so a new target inherits the current
 * position and velocity: nothing queues and nothing snaps back.
 */
export const spring = {
  /** press, stepper, tabs, icon morph. Settles in about 0.34 s, overshoot under 0.4%. */
  snap: { type: "spring", stiffness: 700, damping: 46, mass: 1 },
  /** layout moves, sort and filter, card to detail, route slide. About 0.41 s. */
  smooth: { type: "spring", stiffness: 420, damping: 36, mass: 1 },
  /** drag settle, undo re-insert, first-visit stagger. About 0.42 s. */
  soft: { type: "spring", stiffness: 300, damping: 32, mass: 1 },
} as const satisfies Record<string, Transition>;

/** Durations in seconds (the CSS equivalents are in milliseconds). */
export const dur = {
  press: 0.09,
  fast: 0.15,
  base: 0.22,
  panel: 0.32,
  count: 0.38,
  theme: 0.46,
  /** Total budget for the first-visit stagger. */
  intro: 0.8,
} as const;

export const ease = {
  out: [0.22, 1, 0.36, 1],
  inOut: [0.65, 0, 0.35, 1],
} as const;

/** Press feedback shared by every pressable surface. */
export const PRESS_SCALE = 0.96;

/** Largest magnetic lean, in pixels. */
export const MAGNETIC_MAX_PX = 4;

/** True on devices with a real hover pointer (not touch). */
export function canHover(): boolean {
  return (
    typeof window !== "undefined" &&
    window.matchMedia?.("(hover: hover) and (pointer: fine)").matches === true
  );
}

export function prefersReducedMotion(): boolean {
  return (
    typeof window !== "undefined" &&
    window.matchMedia?.("(prefers-reduced-motion: reduce)").matches === true
  );
}

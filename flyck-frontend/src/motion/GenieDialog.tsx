import { useEffect, useRef, useState, type ReactNode, type RefObject } from "react";
import { dur, ease, prefersReducedMotion } from "./tokens";

interface GenieDialogProps {
  open: boolean;
  onClose: () => void;
  /** The opener. The dialog grows out of it and shrinks back into it. Optional. */
  originRef?: RefObject<HTMLElement | null>;
  /** Accessible name of the dialog. */
  label: string;
  children: ReactNode;
  /** Classes for the panel, for example a width and a background. */
  className?: string;
}

const FULL = "polygon(0 0, 100% 0, 100% 100%, 0 100%)";
const EASING = `cubic-bezier(${ease.inOut.join(", ")})`;

/**
 * Keyframes that squeeze the dialog toward the opener, macOS genie style. This is an
 * approximation (a narrowing clip-path polygon plus translate and scale), not a mesh warp.
 * When the opener is above the dialog the squeeze is mirrored so it always points at it.
 */
function genieKeyframes(dialog: HTMLElement, origin: HTMLElement): Keyframe[] {
  const box = dialog.getBoundingClientRect();
  const from = origin.getBoundingClientRect();
  const dx = from.left + from.width / 2 - (box.left + box.width / 2);
  const dy = from.top + from.height / 2 - (box.top + box.height / 2);
  const sx = Math.min(1, Math.max(0.06, from.width / Math.max(box.width, 1)));
  const sy = Math.min(1, Math.max(0.06, from.height / Math.max(box.height, 1)));
  const below = dy >= 0;

  const mid = below
    ? "polygon(0 0, 100% 0, 72% 100%, 28% 100%)"
    : "polygon(28% 0, 72% 0, 100% 100%, 0 100%)";
  const end = below
    ? "polygon(15% 0, 85% 0, 56% 100%, 44% 100%)"
    : "polygon(44% 0, 56% 0, 85% 100%, 15% 100%)";

  return [
    { transform: "translate(0px, 0px) scale(1, 1)", clipPath: FULL, opacity: 1, offset: 0 },
    {
      transform: `translate(${dx * 0.45}px, ${dy * 0.45}px) scale(${1 - (1 - sx) * 0.45}, ${1 - (1 - sy) * 0.45})`,
      clipPath: mid,
      opacity: 1,
      offset: 0.6,
    },
    {
      transform: `translate(${dx}px, ${dy}px) scale(${sx}, ${sy})`,
      clipPath: end,
      opacity: 0,
      offset: 1,
    },
  ];
}

function play(dialog: HTMLDialogElement, origin: HTMLElement | null, direction: "in" | "out"): Animation {
  const closing = direction === "out";

  if (prefersReducedMotion()) {
    return dialog.animate(
      { opacity: closing ? [1, 0] : [0, 1] },
      { duration: 100, easing: "ease-out", fill: closing ? "forwards" : "backwards" },
    );
  }

  if (!origin) {
    return dialog.animate(
      closing
        ? [{ opacity: 1, transform: "translateY(0) scale(1)" }, { opacity: 0, transform: "translateY(10px) scale(0.97)" }]
        : [{ opacity: 0, transform: "translateY(10px) scale(0.97)" }, { opacity: 1, transform: "translateY(0) scale(1)" }],
      { duration: dur.panel * 1000, easing: EASING, fill: closing ? "forwards" : "backwards" },
    );
  }

  return dialog.animate(genieKeyframes(dialog, origin), {
    duration: dur.panel * 1000,
    easing: EASING,
    direction: closing ? "normal" : "reverse",
    fill: closing ? "forwards" : "backwards",
  });
}

/**
 * Modal dialog on the native <dialog> element, so focus trapping, Escape, the inert
 * background and focus return to the opener come from the platform. It opens out of
 * and closes back into its opener with the genie motion (320 ms), or a short fade with
 * reduced motion.
 */
export default function GenieDialog({
  open,
  onClose,
  originRef,
  label,
  children,
  className = "",
}: GenieDialogProps) {
  const dialogRef = useRef<HTMLDialogElement>(null);
  const animationRef = useRef<Animation | null>(null);
  const [mounted, setMounted] = useState(open);

  if (open && !mounted) setMounted(true);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return;
    const origin = originRef?.current ?? null;

    if (open) {
      if (!dialog.open) dialog.showModal();
      animationRef.current?.cancel();
      animationRef.current = play(dialog, origin, "in");
      // Let the backdrop start transparent for one frame so its fade-in runs.
      const frame = requestAnimationFrame(() => {
        dialog.dataset.state = "open";
      });
      return () => cancelAnimationFrame(frame);
    }

    if (dialog.open) {
      dialog.dataset.state = "closed";
      const closing = play(dialog, origin, "out");
      animationRef.current = closing;
      closing.finished
        .then(() => {
          if (animationRef.current !== closing) return;
          dialog.close();
          setMounted(false);
        })
        .catch(() => {
          // cancelled by a re-open: nothing to clean up
        });
    }
  }, [open, mounted, originRef]);

  useEffect(() => {
    if (!open) return;
    const root = document.documentElement;
    const previous = root.style.overflow;
    root.style.overflow = "hidden";
    return () => {
      root.style.overflow = previous;
    };
  }, [open]);

  if (!mounted) return null;

  return (
    <dialog
      ref={dialogRef}
      className="genie"
      aria-label={label}
      data-state="closed"
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose();
      }}
    >
      <div className={className}>{children}</div>
    </dialog>
  );
}

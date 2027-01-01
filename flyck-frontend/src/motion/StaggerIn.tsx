import { Children, Fragment, useEffect, useState, type ReactNode } from "react";
import { motion, useReducedMotion } from "motion/react";
import { dur, spring } from "./tokens";

/** Approximate time the soft spring takes to settle, used to keep the whole intro under budget. */
const SOFT_SETTLE = 0.42;

interface StaggerInProps {
  children: ReactNode;
  /** sessionStorage key. The intro plays once per browser session per key. */
  storageKey: string;
  className?: string;
}

/**
 * First-visit entrance: children rise in one after another with the soft spring. The
 * delays are scaled so the last child finishes within the 800 ms intro budget however
 * many children there are. After the first visit in a session, or with reduced motion,
 * children render in place with no animation.
 */
export default function StaggerIn({ children, storageKey, className }: StaggerInProps) {
  const reduced = useReducedMotion();
  const [isFirstVisit] = useState(() => {
    try {
      return sessionStorage.getItem(storageKey) === null;
    } catch {
      return false;
    }
  });

  useEffect(() => {
    try {
      sessionStorage.setItem(storageKey, "1");
    } catch {
      // storage blocked: the intro may replay, which is harmless
    }
  }, [storageKey]);

  const items = Children.toArray(children);
  const animated = isFirstVisit && !reduced;
  const step = Math.min(0.06, (dur.intro - SOFT_SETTLE) / Math.max(items.length - 1, 1));

  return (
    <div className={className}>
      {items.map((child, index) =>
        animated ? (
          <motion.div
            key={index}
            initial={{ opacity: 0, y: 12 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ ...spring.soft, delay: index * step }}
          >
            {child}
          </motion.div>
        ) : (
          <Fragment key={index}>{child}</Fragment>
        ),
      )}
    </div>
  );
}

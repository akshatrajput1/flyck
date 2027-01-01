import type { ReactNode } from "react";

interface CollapseProps {
  open: boolean;
  children: ReactNode;
  className?: string;
}

/**
 * Opens and closes a row by animating grid-template-rows between 0fr and 1fr (220 ms),
 * so height is never animated. Closed content is removed from the tab order and the
 * accessibility tree via `inert`.
 */
export default function Collapse({ open, children, className }: CollapseProps) {
  return (
    <div className="collapse" data-open={open} inert={!open}>
      <div className="collapse-inner">
        <div className={className}>{children}</div>
      </div>
    </div>
  );
}

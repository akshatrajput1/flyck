import CheckmarkDraw from "./CheckmarkDraw";

export interface StepNode {
  key: string;
  label: string;
}

interface ConnectedStepperProps {
  steps: StepNode[];
  activeIndex: number;
  className?: string;
}

/**
 * Continuous connected progress stepper with a smooth animated track fill
 * from each completed node to the next active node.
 */
export default function ConnectedStepper({
  steps,
  activeIndex,
  className = "",
}: ConnectedStepperProps) {
  const safeIndex = Math.max(0, Math.min(steps.length - 1, activeIndex));
  const fillFraction = steps.length > 1 ? safeIndex / (steps.length - 1) : 1;

  return (
    <div className={`w-full ${className}`} role="list" aria-label="Order progress">
      <div className="relative flex items-start justify-between">
        {/* Continuous background track */}
        <div
          aria-hidden="true"
          className="absolute top-[11px] left-3 right-3 h-[2px] rounded-full bg-[var(--border-strong)]"
        />
        {/* Animated active fill track */}
        <div
          aria-hidden="true"
          className="absolute top-[11px] left-3 right-3 h-[2px] rounded-full bg-[var(--accent)] origin-left"
          style={{
            transform: `scaleX(${fillFraction})`,
            transition: "transform 480ms cubic-bezier(0.22, 1, 0.36, 1)",
          }}
        />

        {steps.map((step, idx) => {
          const completed = idx < safeIndex;
          const active = idx === safeIndex;
          return (
            <div
              key={step.key}
              role="listitem"
              aria-current={active ? "step" : undefined}
              className="relative z-10 flex flex-col items-center gap-2"
            >
              <div
                className={`w-6 h-6 rounded-full flex items-center justify-center border transition-colors duration-300 ${
                  completed
                    ? "bg-[var(--accent)] border-[var(--accent)] text-[var(--accent-ink)]"
                    : active
                      ? "bg-[var(--surface-2)] border-[var(--accent)] text-[var(--ink-primary)]"
                      : "bg-[var(--surface-1)] border-[var(--border-strong)] text-[var(--ink-muted)]"
                }`}
              >
                {completed ? (
                  <CheckmarkDraw
                    checked={true}
                    size={16}
                    strokeWidth={2.2}
                    color="var(--accent-ink)"
                  />
                ) : (
                  <span
                    className={`w-2 h-2 rounded-full transition-transform duration-300 ${
                      active
                        ? "bg-[var(--accent)] scale-100"
                        : "bg-[var(--ink-muted)] scale-75 opacity-40"
                    }`}
                  />
                )}
              </div>
              <span
                className={`text-[11px] font-medium whitespace-nowrap transition-colors ${
                  active || completed
                    ? "text-[var(--ink-primary)]"
                    : "text-[var(--ink-muted)]"
                }`}
              >
                {step.label}
              </span>
            </div>
          );
        })}
      </div>
    </div>
  );
}

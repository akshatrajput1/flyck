import { useEffect, useState, type ReactNode } from "react";

interface SkeletonFadeProps {
  loading: boolean;
  skeleton: ReactNode;
  children: ReactNode;
  className?: string;
}

/**
 * Overlapping crossfade from dimension-matched skeleton placeholder into loaded content
 * (keeps skeleton mounted during the fade-out window for zero hard cut / minimal CLS).
 */
export default function SkeletonFade({
  loading,
  skeleton,
  children,
  className = "",
}: SkeletonFadeProps) {
  const [renderSkeleton, setRenderSkeleton] = useState(loading);

  useEffect(() => {
    if (loading) {
      const showTimer = window.setTimeout(() => setRenderSkeleton(true), 0);
      return () => window.clearTimeout(showTimer);
    }
    const hideTimer = window.setTimeout(() => setRenderSkeleton(false), 280);
    return () => window.clearTimeout(hideTimer);
  }, [loading]);

  return (
    <div className={`relative ${className}`}>
      <div
        style={{
          opacity: loading ? 0 : 1,
          transition: "opacity 280ms cubic-bezier(0.22, 1, 0.36, 1)",
          pointerEvents: loading ? "none" : "auto",
        }}
      >
        {children}
      </div>
      {renderSkeleton && (
        <div
          aria-busy={loading}
          aria-hidden={!loading}
          className="absolute inset-0 z-10"
          style={{
            opacity: loading ? 1 : 0,
            pointerEvents: loading ? "auto" : "none",
            transition: "opacity 260ms cubic-bezier(0.22, 1, 0.36, 1)",
          }}
        >
          {skeleton}
        </div>
      )}
    </div>
  );
}

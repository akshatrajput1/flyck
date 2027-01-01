import { useCallback, useEffect, useId, useRef, useState } from "react";
import { motion, useReducedMotion } from "motion/react";

interface FlyckSplashProps {
  theme?: "dark" | "light";
  tagline?: string;
  showTagline?: boolean;
  onComplete?: () => void;
}

function getDocumentTheme(): "dark" | "light" {
  if (typeof document === "undefined") return "light";
  return document.documentElement.getAttribute("data-theme") === "dark"
    ? "dark"
    : "light";
}

export function FlyckSplash({
  theme,
  tagline = "Everyday essentials, delivered in a flick!",
  showTagline = true,
  onComplete,
}: FlyckSplashProps) {
  const prefersReduced = useReducedMotion();
  const [documentTheme, setDocumentTheme] = useState<"dark" | "light">(
    getDocumentTheme,
  );
  const isDark = (theme ?? documentTheme) === "dark";

  useEffect(() => {
    if (theme) return;
    const observer = new MutationObserver(() =>
      setDocumentTheme(getDocumentTheme()),
    );
    observer.observe(document.documentElement, {
      attributes: true,
      attributeFilter: ["data-theme"],
    });
    return () => observer.disconnect();
  }, [theme]);

  // Lock colors to match public/theme-init.js exactly
  const bg = isDark ? "#0F1411" : "#F2F7F4";
  const wordmark = isDark ? "#F2F7F4" : "#0F1F18";
  const taglineColor = isDark ? "#DCE7E1" : "#2A4035";

  // Collision-safe mask IDs (strip colons from React useId for SVG url(#...))
  const uid = useId().replace(/[^a-zA-Z0-9_-]/g, "");
  const lowerVeinId = `flyck-lower-vein-${uid}`;
  const upperVeinId = `flyck-upper-vein-${uid}`;
  const lowerWipeId = `flyck-lower-wipe-${uid}`;

  const doneRef = useRef(false);
  const onCompleteRef = useRef(onComplete);

  useEffect(() => {
    onCompleteRef.current = onComplete;
  }, [onComplete]);

  const finish = useCallback(() => {
    if (doneRef.current) return;
    doneRef.current = true;
    onCompleteRef.current?.();
  }, []);

  useEffect(() => {
    // Reduced motion shows the finished lockup with no animation, so hold it long enough to read.
    const delayMs = prefersReduced ? 1400 : showTagline ? 4600 : 3800;
    const timer = window.setTimeout(finish, delayMs);

    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") finish();
    };
    window.addEventListener("keydown", onKeyDown);

    return () => {
      window.clearTimeout(timer);
      window.removeEventListener("keydown", onKeyDown);
    };
  }, [finish, prefersReduced, showTagline]);

  return (
    <motion.div
      role="status"
      aria-label="Loading Flyck"
      onClick={finish}
      initial={{ opacity: 1 }}
      exit={{ opacity: 0, pointerEvents: "none" }}
      transition={{ duration: prefersReduced ? 0.2 : 0.45, ease: "easeOut" }}
      className="fixed inset-0 z-[100] flex flex-col items-center justify-center overflow-hidden select-none"
      style={{ backgroundColor: bg }}
    >
      {/* Rounded-square Flyck app icon */}
      <motion.div
        initial={prefersReduced ? false : { opacity: 0, scale: 0.55, y: 52 }}
        animate={{ opacity: 1, scale: 1, y: 0 }}
        transition={
          prefersReduced
            ? { duration: 0 }
            : {
                opacity: { duration: 0.28, ease: "easeOut" },
                scale: {
                  type: "spring",
                  stiffness: 210,
                  damping: 18,
                  mass: 0.9,
                },
                y: { delay: 2.58, duration: 1.12, ease: [0.83, 0, 0.17, 1] },
              }
        }
        className="w-32 h-32 sm:w-36 sm:h-36"
      >
        <svg
          viewBox="0 0 200 200"
          className="w-full h-full"
          xmlns="http://www.w3.org/2000/svg"
          aria-hidden="true"
        >
          <defs>
            <mask id={lowerVeinId} maskUnits="userSpaceOnUse">
              <rect width="200" height="200" fill="white" />
              <path
                d="M 55 138 C 76 112 104 97 134 84"
                fill="none"
                stroke="black"
                strokeWidth="4.5"
                strokeLinecap="round"
              />
            </mask>
            <mask id={upperVeinId} maskUnits="userSpaceOnUse">
              <rect width="200" height="200" fill="white" />
              <path
                d="M 80 74 C 96 60 112 52 128 46"
                fill="none"
                stroke="black"
                strokeWidth="3.6"
                strokeLinecap="round"
              />
            </mask>
            <mask id={lowerWipeId} maskUnits="userSpaceOnUse">
              <g transform="rotate(-37 102 108)">
                <motion.rect
                  x="20"
                  y="40"
                  height="140"
                  fill="white"
                  initial={prefersReduced ? { width: 175 } : { width: 0 }}
                  animate={{ width: 175 }}
                  transition={
                    prefersReduced
                      ? { duration: 0 }
                      : { delay: 1.2, duration: 0.85, ease: [0.22, 1, 0.36, 1] }
                  }
                />
              </g>
            </mask>
          </defs>

          <rect
            x="12"
            y="12"
            width="176"
            height="176"
            rx="44"
            ry="44"
            fill="#143A2A"
            stroke="#275741"
            strokeWidth={isDark ? 2 : 0}
          />

          <g mask={`url(#${lowerWipeId})`}>
            <path
              d="M 46 152 C 51 140 57 128 65 117 C 76 99 98 86 122 80 C 134 77 146 73 154 66 C 151 86 138 106 118 117 C 102 126 83 128 69 131 C 61 133 55 142 52 153 Z"
              fill="#F2F7F4"
              mask={`url(#${lowerVeinId})`}
            />
          </g>

          <motion.path
            d="M 74 79 C 78 58 96 48 118 46 C 127 45 135 41 140 36 C 139 54 126 70 107 75 C 95 78 83 78 74 79 Z"
            fill="#FFC824"
            mask={`url(#${upperVeinId})`}
            style={{ transformOrigin: "78px 76px", transformBox: "view-box" }}
            initial={
              prefersReduced
                ? false
                : { opacity: 0, x: -14, y: 14, rotate: -14, scale: 0.65 }
            }
            animate={{ opacity: 1, x: 0, y: 0, rotate: 0, scale: 1 }}
            transition={
              prefersReduced
                ? { duration: 0 }
                : { delay: 1.72, type: "spring", stiffness: 320, damping: 20 }
            }
          />
        </svg>
      </motion.div>

      {/* Masked wordmark (pb-3 keeps the 'y' descender unclipped) */}
      <div className="overflow-hidden mt-4 pb-3">
        <motion.div
          initial={
            prefersReduced
              ? false
              : { y: "108%", opacity: 0, letterSpacing: "-0.01em" }
          }
          animate={{ y: "0%", opacity: 1, letterSpacing: "-0.04em" }}
          transition={
            prefersReduced
              ? { duration: 0 }
              : { delay: 2.78, duration: 0.9, ease: [0.22, 1, 0.36, 1] }
          }
          className="text-5xl sm:text-6xl font-extrabold leading-none"
          style={{ color: wordmark }}
        >
          Flyck
        </motion.div>
      </div>

      {/* Tagline */}
      {showTagline && (
        <motion.p
          initial={prefersReduced ? false : { opacity: 0, y: 14 }}
          animate={{ opacity: 1, y: 0 }}
          transition={
            prefersReduced
              ? { duration: 0 }
              : { delay: 3.6, duration: 0.8, ease: [0.22, 1, 0.36, 1] }
          }
          className="mt-2 text-sm sm:text-base font-medium text-center px-6"
          style={{ color: taglineColor }}
        >
          {tagline}
        </motion.p>
      )}
    </motion.div>
  );
}

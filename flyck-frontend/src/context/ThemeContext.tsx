import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useRef,
  useState,
  type MouseEvent as ReactMouseEvent,
  type ReactNode,
} from "react";
import { dur, prefersReducedMotion } from "../motion/tokens";

export type FlyckTheme = "light" | "dark";

interface ThemeOrigin {
  x: number;
  y: number;
}

interface ThemeContextValue {
  theme: FlyckTheme;
  /** Switches theme with an ink-spread from the pointer (or the element centre for keyboard). */
  toggleTheme: (e?: ReactMouseEvent<HTMLElement> | ThemeOrigin) => void;
  /** Explicit choice: saved, and from then on the system setting no longer applies. */
  setTheme: (theme: FlyckTheme) => void;
}

const ThemeContext = createContext<ThemeContextValue | null>(null);

/** Same key as public/theme-init.js. The legacy `flyck_theme` key is ignored on purpose. */
const STORAGE_KEY = "flyck_theme_choice";
const THEME_COLOR: Record<FlyckTheme, string> = { light: "#f2f7f4", dark: "#0f1411" };

function readSavedChoice(): FlyckTheme | null {
  try {
    const saved = localStorage.getItem(STORAGE_KEY);
    return saved === "dark" || saved === "light" ? saved : null;
  } catch {
    return null;
  }
}

function systemTheme(): FlyckTheme {
  return window.matchMedia?.("(prefers-color-scheme: dark)").matches ? "dark" : "light";
}

function applyThemeToDom(theme: FlyckTheme) {
  const root = document.documentElement;
  root.setAttribute("data-theme", theme);
  root.style.colorScheme = theme;
  document
    .querySelector('meta[name="theme-color"]')
    ?.setAttribute("content", THEME_COLOR[theme]);
}

export function ThemeProvider({ children }: { children: ReactNode }) {
  const [theme, setThemeState] = useState<FlyckTheme>(() => {
    const fromDom = document.documentElement.getAttribute("data-theme");
    if (fromDom === "dark" || fromDom === "light") return fromDom;
    return readSavedChoice() ?? systemTheme();
  });
  const hasExplicitChoice = useRef(readSavedChoice() !== null);

  useEffect(() => {
    applyThemeToDom(theme);
  }, [theme]);

  // Follow the system setting until the user makes an explicit choice.
  useEffect(() => {
    const query = window.matchMedia?.("(prefers-color-scheme: dark)");
    if (!query) return;
    const onChange = () => {
      if (!hasExplicitChoice.current) setThemeState(query.matches ? "dark" : "light");
    };
    query.addEventListener("change", onChange);
    return () => query.removeEventListener("change", onChange);
  }, []);

  const saveChoice = useCallback((next: FlyckTheme) => {
    hasExplicitChoice.current = true;
    try {
      localStorage.setItem(STORAGE_KEY, next);
    } catch {
      // storage blocked: the choice still applies for this session
    }
  }, []);

  const setTheme = useCallback(
    (next: FlyckTheme) => {
      saveChoice(next);
      setThemeState(next);
    },
    [saveChoice],
  );

  const toggleTheme = useCallback(
    (originOrEvent?: ReactMouseEvent<HTMLElement> | ThemeOrigin) => {
      const next: FlyckTheme = theme === "light" ? "dark" : "light";
      saveChoice(next);

      let x = window.innerWidth / 2;
      let y = 28;
      if (originOrEvent && "clientX" in originOrEvent) {
        if (originOrEvent.clientX === 0 && originOrEvent.clientY === 0) {
          const rect = originOrEvent.currentTarget.getBoundingClientRect();
          x = rect.left + rect.width / 2;
          y = rect.top + rect.height / 2;
        } else {
          x = originOrEvent.clientX;
          y = originOrEvent.clientY;
        }
      } else if (originOrEvent && "x" in originOrEvent) {
        x = originOrEvent.x;
        y = originOrEvent.y;
      }

      const endRadius = Math.hypot(
        Math.max(x, window.innerWidth - x),
        Math.max(y, window.innerHeight - y),
      );

      const docWithVt = document as Document & {
        startViewTransition?: (cb: () => void) => { ready: Promise<void> };
      };

      if (prefersReducedMotion() || typeof docWithVt.startViewTransition !== "function") {
        applyThemeToDom(next);
        setThemeState(next);
        return;
      }

      const transition = docWithVt.startViewTransition(() => {
        applyThemeToDom(next);
        setThemeState(next);
      });

      transition.ready
        .then(() => {
          document.documentElement.animate(
            {
              clipPath: [
                `circle(0px at ${x}px ${y}px)`,
                `circle(${endRadius}px at ${x}px ${y}px)`,
              ],
            },
            {
              duration: dur.theme * 1000,
              easing: "cubic-bezier(0.22, 1, 0.36, 1)",
              pseudoElement: "::view-transition-new(root)",
            },
          );
        })
        .catch(() => {
          // interrupted view transition: the theme has already been applied
        });
    },
    [theme, saveChoice],
  );

  return (
    <ThemeContext.Provider value={{ theme, toggleTheme, setTheme }}>
      {children}
    </ThemeContext.Provider>
  );
}

// eslint-disable-next-line react-refresh/only-export-components
export function useTheme(): ThemeContextValue {
  const ctx = useContext(ThemeContext);
  if (!ctx) {
    throw new Error("useTheme must be used inside ThemeProvider");
  }
  return ctx;
}

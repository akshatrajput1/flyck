import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useState,
  type MouseEvent as ReactMouseEvent,
  type ReactNode,
} from "react";

export type FlyckTheme = "light" | "dark";

interface ThemeOrigin {
  x: number;
  y: number;
}

interface ThemeContextValue {
  theme: FlyckTheme;
  toggleTheme: (e?: ReactMouseEvent<HTMLElement> | ThemeOrigin) => void;
  setTheme: (theme: FlyckTheme) => void;
}

const ThemeContext = createContext<ThemeContextValue | null>(null);

function applyThemeToDom(theme: FlyckTheme) {
  if (theme === "dark") {
    document.documentElement.setAttribute("data-theme", "dark");
  } else {
    document.documentElement.removeAttribute("data-theme");
  }
}

export function ThemeProvider({ children }: { children: ReactNode }) {
  const [theme, setThemeState] = useState<FlyckTheme>(() => {
    try {
      const saved = localStorage.getItem("flyck_theme");
      return saved === "dark" ? "dark" : "light";
    } catch {
      return "light";
    }
  });

  useEffect(() => {
    applyThemeToDom(theme);
    try {
      localStorage.setItem("flyck_theme", theme);
    } catch {
      // ignore storage errors
    }
  }, [theme]);

  const setTheme = useCallback((next: FlyckTheme) => setThemeState(next), []);

  const toggleTheme = useCallback(
    (originOrEvent?: ReactMouseEvent<HTMLElement> | ThemeOrigin) => {
      const next: FlyckTheme = theme === "light" ? "dark" : "light";

      const prefersReduced =
        typeof window !== "undefined" &&
        window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;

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
        startViewTransition?: (cb: () => void) => {
          ready: Promise<void>;
        };
      };

      if (prefersReduced || typeof docWithVt.startViewTransition !== "function") {
        // Gentle opacity fallback for browsers without View Transitions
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
              duration: 460,
              easing: "cubic-bezier(0.22, 1, 0.36, 1)",
              pseudoElement: "::view-transition-new(root)",
            },
          );
        })
        .catch(() => {
          // ignore interrupted view transition
        });
    },
    [theme],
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

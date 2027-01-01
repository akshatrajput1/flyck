import { useEffect, useRef, useState } from "react";
import {
  Search,
  MapPin,
  Sun,
  Moon,
  LogOut,
  ShoppingBag,
  SlidersHorizontal,
  LifeBuoy,
  UserRound,
} from "lucide-react";
import { opticalLogoSize } from "../lib/logo";
import { useSearchShortcutLabel, useModifierLabel } from "../lib/platform";
import { useAuth } from "../context/AuthContext";
import { useTheme } from "../context/ThemeContext";
import MorphIcon from "./ui/MorphIcon";
import AnimatedNumber from "./ui/AnimatedNumber";

/** Square glyph balanced to the wordmark's optical weight (aspect 1, about 28px). */
const BRAND_MARK = opticalLogoSize(1, 28 * 28);

export interface NavbarProps {
  onOpenCockpit: () => void;
  onOpenSearch?: () => void;
  onOpenPinPicker?: () => void;
  onOpenAiChef?: () => void;
  onOpenGoalPlan?: () => void;
  onOpenSharedCart?: () => void;
  onOpenCart?: () => void;
  onOpenSupport?: () => void;
  onGoHome?: () => void;
  deliveryEtaMinutes?: number | null;
  storeArea?: string | null;
  cartCount?: number;
}

const ROLE_SWITCH_HINT = "Customer, Picker, Rider or Admin";

export default function Navbar({
  onOpenCockpit,
  onOpenSearch,
  onOpenPinPicker,
  onOpenAiChef,
  onOpenGoalPlan,
  onOpenSharedCart,
  onOpenCart,
  onOpenSupport,
  onGoHome,
  deliveryEtaMinutes,
  storeArea,
  cartCount = 0,
}: NavbarProps) {
  const searchShortcut = useSearchShortcutLabel();
  const modifier = useModifierLabel();
  const { auth, logout } = useAuth();
  const { theme, toggleTheme } = useTheme();
  const isCustomer = auth?.role === "CUSTOMER";
  const roleLabel = auth ? auth.role.charAt(0) + auth.role.slice(1).toLowerCase() : "Roles";

  const [menuOpen, setMenuOpen] = useState(false);
  const menuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!menuOpen) return;
    const onPointerDown = (event: PointerEvent) => {
      if (!menuRef.current?.contains(event.target as Node)) setMenuOpen(false);
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") setMenuOpen(false);
    };
    document.addEventListener("pointerdown", onPointerDown);
    document.addEventListener("keydown", onKeyDown);
    return () => {
      document.removeEventListener("pointerdown", onPointerDown);
      document.removeEventListener("keydown", onKeyDown);
    };
  }, [menuOpen]);

  const themeToggle = (size: string) => (
    <button
      type="button"
      onClick={(e) => toggleTheme(e)}
      aria-label={`Switch to ${theme === "light" ? "dark" : "light"} theme`}
      className={`btn-tactile ${size} shrink-0 rounded-full flex items-center justify-center text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer`}
    >
      <MorphIcon
        active={theme === "dark"}
        size={16}
        iconA={<Moon className="w-4 h-4" />}
        iconB={<Sun className="w-4 h-4" />}
      />
    </button>
  );

  const menuItemClass =
    "btn-tactile flex w-full min-h-[44px] items-center gap-3 rounded-[12px] px-3 text-left text-sm font-medium text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer";

  return (
    <header className="sticky top-0 z-30 apple-glass-bar border-b">
      <div className="max-w-[1440px] mx-auto px-4 sm:px-6 h-14 flex items-center justify-between gap-2 md:gap-4">
        {/* Left: wordmark (+ delivery pill from md up; the Home banner carries it on phones) */}
        <div className="flex items-center gap-3 min-w-0">
          <button
            type="button"
            onClick={onGoHome}
            aria-label="Flyck home"
            className="btn-tactile inline-flex items-center gap-2 font-display text-[19px] font-bold tracking-tight text-[var(--ink-primary)] shrink-0 whitespace-nowrap cursor-pointer"
          >
            <span
              aria-hidden="true"
              className="inline-flex shrink-0 items-center justify-center"
              style={{ width: BRAND_MARK.width, height: BRAND_MARK.height }}
            >
              <img
                src="/flyck-logo.png"
                alt=""
                draggable={false}
                className="h-full w-full select-none object-contain"
              />
            </span>
            Flyck
          </button>

          {isCustomer && onOpenPinPicker && (
            <button
              type="button"
              onClick={onOpenPinPicker}
              className="btn-tactile hidden md:flex items-center gap-2 px-3 py-1 rounded-full hover:bg-[var(--surface-3)] transition-colors text-left min-w-0 max-w-[240px] cursor-pointer"
            >
              <span className="w-6 h-6 rounded-full bg-[var(--accent)] text-[var(--accent-ink)] flex items-center justify-center shrink-0">
                <MapPin className="w-3.5 h-3.5" />
              </span>
              <div className="min-w-0 leading-tight">
                <div className="num-slashed text-[11px] font-bold text-[var(--ink-primary)] truncate">
                  {deliveryEtaMinutes ? (
                    <AnimatedNumber value={deliveryEtaMinutes} suffix=" min" />
                  ) : (
                    "Select pin"
                  )}
                </div>
                <div className="text-[11px] text-[var(--ink-secondary)] truncate">
                  {storeArea || "Set delivery location"}
                </div>
              </div>
            </button>
          )}
        </div>

        {/* Center: desktop search pill */}
        {isCustomer && onOpenSearch && (
          <button
            type="button"
            onClick={onOpenSearch}
            className="btn-tactile hidden md:flex items-center justify-between gap-3 flex-1 max-w-md h-9 px-3 rounded-full bg-[var(--surface-3)] hover:bg-[var(--flyck-studio-hover)] border border-[var(--border-subtle)] text-xs text-[var(--ink-secondary)] cursor-pointer"
          >
            <span className="inline-flex items-center gap-2 truncate">
              <Search className="w-3.5 h-3.5 shrink-0" />
              Search essentials, brands, dishes…
            </span>
            <kbd className="px-2 py-0.5 rounded-full bg-[var(--surface-2)] border border-[var(--border-subtle)] text-[11px] font-mono text-[var(--ink-muted)] shrink-0 whitespace-nowrap">
              {searchShortcut}
            </kbd>
          </button>
        )}

        {/* Right, mobile (< md): icon-only search, theme and one account menu */}
        <div className="flex md:hidden items-center gap-2 shrink-0">
          {isCustomer && onOpenSearch && (
            <button
              type="button"
              onClick={onOpenSearch}
              aria-label="Search catalog"
              className="btn-tactile w-11 h-11 shrink-0 rounded-full flex items-center justify-center text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer"
            >
              <Search className="w-[18px] h-[18px]" />
            </button>
          )}

          {themeToggle("w-11 h-11")}

          {auth ? (
            <div ref={menuRef} className="relative shrink-0">
              <button
                type="button"
                onClick={() => setMenuOpen((open) => !open)}
                aria-label="Account menu"
                aria-haspopup="menu"
                aria-expanded={menuOpen}
                className="btn-tactile w-11 h-11 rounded-full flex items-center justify-center text-[var(--ink-primary)] bg-[var(--surface-3)] cursor-pointer"
              >
                <UserRound className="w-[18px] h-[18px]" />
              </button>
              {menuOpen && (
                <div
                  role="menu"
                  aria-label="Account"
                  className="absolute right-0 top-[calc(100%+8px)] z-40 w-64 rounded-[16px] border border-[var(--border-subtle)] bg-[var(--surface-2)] p-1.5 shadow-[var(--shadow-card),var(--rim)]"
                >
                  <div className="px-3 pb-1 pt-2 text-xs text-[var(--ink-secondary)]">
                    Signed in as {roleLabel}
                  </div>
                  {isCustomer && onOpenSupport && (
                    <button
                      type="button"
                      role="menuitem"
                      onClick={() => {
                        setMenuOpen(false);
                        onOpenSupport();
                      }}
                      className={menuItemClass}
                    >
                      <LifeBuoy className="w-4 h-4 shrink-0 text-[var(--ink-secondary)]" />
                      Help
                    </button>
                  )}
                  <button
                    type="button"
                    role="menuitem"
                    onClick={() => {
                      setMenuOpen(false);
                      onOpenCockpit();
                    }}
                    className={menuItemClass}
                  >
                    <SlidersHorizontal className="w-4 h-4 shrink-0 text-[var(--ink-secondary)]" />
                    <span className="min-w-0">
                      <span className="block">Switch role</span>
                      <span className="block truncate text-xs font-normal text-[var(--ink-secondary)]">
                        {ROLE_SWITCH_HINT}
                      </span>
                    </span>
                  </button>
                  <button
                    type="button"
                    role="menuitem"
                    onClick={() => {
                      setMenuOpen(false);
                      logout();
                    }}
                    className={`${menuItemClass} text-[var(--status-danger)] hover:bg-[var(--status-danger-soft)]`}
                  >
                    <LogOut className="w-4 h-4 shrink-0" />
                    Sign out
                  </button>
                </div>
              )}
            </div>
          ) : (
            <button
              type="button"
              onClick={onOpenCockpit}
              aria-label="Switch demo role"
              className="btn-tactile min-h-[44px] shrink-0 whitespace-nowrap px-4 rounded-full inline-flex items-center justify-center gap-2 text-[13px] font-medium text-[var(--ink-primary)] border border-[var(--border-subtle)] hover:bg-[var(--surface-3)] cursor-pointer"
            >
              <SlidersHorizontal className="w-3.5 h-3.5 shrink-0" />
              Roles
            </button>
          )}
        </div>

        {/* Right, desktop (md+): full labels */}
        <div className="hidden md:flex items-center gap-2 shrink-0">
          {isCustomer && (
            <nav className="hidden xl:flex items-center gap-1 mr-1 text-xs font-medium text-[var(--ink-secondary)]">
              {[
                { label: "Shop", onClick: onGoHome },
                { label: "Dish-to-Cart", onClick: onOpenAiChef },
                { label: "Goal Plan", onClick: onOpenGoalPlan },
                { label: "Shared Cart", onClick: onOpenSharedCart },
              ].map((link) => (
                <button
                  key={link.label}
                  type="button"
                  onClick={link.onClick}
                  className="btn-tactile px-3 py-1 rounded-full whitespace-nowrap hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer"
                >
                  {link.label}
                </button>
              ))}
            </nav>
          )}

          {themeToggle("w-9 h-9")}

          {isCustomer && onOpenSupport && (
            <button
              type="button"
              onClick={onOpenSupport}
              aria-label="Open Flyck Support"
              className="expanding-btn expanding-keep btn-tactile h-9 min-w-9 px-2.5 rounded-full inline-flex items-center justify-center text-xs font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer whitespace-nowrap shrink-0"
            >
              <LifeBuoy className="w-4 h-4 shrink-0" />
              <span className="expanding-label inline-grid">
                <span>Help</span>
              </span>
            </button>
          )}

          <button
            type="button"
            onClick={onOpenCockpit}
            title={`Switch role (${modifier === "Ctrl" ? "Ctrl" : "Control"} + Shift + D)`}
            aria-label="Switch demo role"
            className="expanding-btn expanding-keep btn-tactile h-9 px-3 rounded-full inline-flex items-center justify-center text-xs font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] border border-[var(--border-subtle)] cursor-pointer whitespace-nowrap shrink-0"
          >
            <SlidersHorizontal className="w-3.5 h-3.5 shrink-0" />
            <span className="expanding-label inline-grid">
              <span>{roleLabel}</span>
            </span>
          </button>

          {isCustomer && onOpenCart && (
            <button
              type="button"
              onClick={onOpenCart}
              aria-label="Open bag"
              className="inline-flex items-center gap-2 h-9 px-4 rounded-full apple-btn-primary text-xs font-bold cursor-pointer num-slashed whitespace-nowrap"
            >
              <ShoppingBag className="w-3.5 h-3.5" />
              {cartCount > 0 ? <AnimatedNumber value={cartCount} /> : <span>Bag</span>}
            </button>
          )}

          {auth && (
            <button
              type="button"
              onClick={logout}
              aria-label="Sign out"
              title="Sign out"
              className="expanding-btn expanding-keep btn-tactile h-9 px-3 rounded-full flex items-center justify-center text-[var(--ink-secondary)] hover:text-[var(--status-danger)] hover:bg-[var(--status-danger-soft)] cursor-pointer whitespace-nowrap shrink-0"
            >
              <LogOut className="w-4 h-4 shrink-0" />
              <span className="expanding-label hidden lg:inline-grid text-xs font-medium">
                <span>Sign out</span>
              </span>
            </button>
          )}
        </div>
      </div>
    </header>
  );
}

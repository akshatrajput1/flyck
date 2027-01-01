import {
  Search,
  MapPin,
  Sun,
  Moon,
  LogOut,
  ShoppingBag,
  SlidersHorizontal,
  Sprout,
  LifeBuoy,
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

  return (
    <header className="sticky top-0 z-30 apple-glass-bar border-b">
      <div className="max-w-[1440px] mx-auto px-4 sm:px-6 h-14 flex items-center justify-between gap-2 sm:gap-4">
        {/* Left: Wordmark + Delivery ETA Trigger */}
        <div className="flex items-center gap-3 min-w-0">
          <button
            type="button"
            onClick={onGoHome}
            aria-label="Flyck home"
            className="btn-tactile inline-flex items-center gap-2 font-display text-[19px] font-bold tracking-tight text-[var(--ink-primary)] shrink-0 cursor-pointer"
          >
            <span
              aria-hidden="true"
              className="inline-flex items-center justify-center rounded-[8px] bg-[var(--brand-soft)] text-[var(--brand-ink)]"
              style={{ width: BRAND_MARK.width, height: BRAND_MARK.height }}
            >
              <Sprout className="w-4 h-4" strokeWidth={2} />
            </span>
            Flyck
          </button>

          {isCustomer && onOpenPinPicker && (
            <button
              type="button"
              onClick={onOpenPinPicker}
              className="btn-tactile flex items-center gap-2 px-3 py-1 rounded-full hover:bg-[var(--surface-3)] transition-colors text-left min-w-0 max-w-[180px] sm:max-w-[240px] cursor-pointer"
            >
              <span className="w-6 h-6 rounded-full bg-[var(--accent)] text-[var(--accent-ink)] flex items-center justify-center shrink-0">
                <MapPin className="w-3.5 h-3.5" />
              </span>
              <div className="min-w-0 leading-tight">
                <div className="text-[11px] font-bold text-[var(--ink-primary)] tabular-nums truncate">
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

        {/* Right: Minimal Nav Links + Tactile Controls */}
        <div className="flex items-center gap-1 sm:gap-2 shrink-0">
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
                  className="btn-tactile px-3 py-1 rounded-full hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer"
                >
                  {link.label}
                </button>
              ))}
            </nav>
          )}

          {isCustomer && onOpenSearch && (
            <button
              type="button"
              onClick={onOpenSearch}
              aria-label="Search catalog"
              className="btn-tactile md:hidden w-10 h-10 rounded-full flex items-center justify-center text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer"
            >
              <Search className="w-[18px] h-[18px]" />
            </button>
          )}

          {/* Origin-based circular reveal theme toggle with icon morph */}
          <button
            type="button"
            onClick={(e) => toggleTheme(e)}
            aria-label={`Switch to ${theme === "light" ? "dark" : "light"} theme`}
            className="btn-tactile w-9 h-9 rounded-full flex items-center justify-center text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer"
          >
            <MorphIcon
              active={theme === "dark"}
              size={16}
              iconA={<Moon className="w-4 h-4" />}
              iconB={<Sun className="w-4 h-4" />}
            />
          </button>

          {isCustomer && onOpenSupport && (
            <button
              type="button"
              onClick={onOpenSupport}
              aria-label="Open Flyck Support"
              className="expanding-btn expanding-keep btn-tactile h-9 min-w-9 px-2.5 rounded-full inline-flex items-center justify-center text-xs font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] cursor-pointer whitespace-nowrap shrink-0"
            >
              <LifeBuoy className="w-4 h-4 shrink-0" />
              <span className="expanding-label hidden md:inline-grid">
                <span>Help</span>
              </span>
            </button>
          )}

          {/* Expanding utility button for Role Switcher */}
          <button
            type="button"
            onClick={onOpenCockpit}
            title={`Switch role (${modifier === "Ctrl" ? "Ctrl" : "Control"} + Shift + D)`}
            aria-label="Switch demo role"
            className="expanding-btn expanding-keep btn-tactile h-9 px-3 rounded-full inline-flex items-center justify-center text-xs font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)] hover:bg-[var(--surface-3)] border border-[var(--border-subtle)] cursor-pointer"
          >
            <SlidersHorizontal className="w-3.5 h-3.5 shrink-0" />
            <span className="expanding-label hidden sm:inline-grid">
              <span>
                {auth ? auth.role.charAt(0) + auth.role.slice(1).toLowerCase() : "Roles"}
              </span>
            </span>
          </button>

          {isCustomer && onOpenCart && (
            <button
              type="button"
              onClick={onOpenCart}
              aria-label="Open basket"
              className="hidden md:inline-flex items-center gap-2 h-9 px-4 rounded-full apple-btn-primary text-xs font-bold cursor-pointer tabular-nums"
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
              className="expanding-btn expanding-keep btn-tactile h-9 px-3 rounded-full flex items-center justify-center text-[var(--ink-secondary)] hover:text-[var(--status-danger)] hover:bg-[var(--status-danger-soft)] cursor-pointer"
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

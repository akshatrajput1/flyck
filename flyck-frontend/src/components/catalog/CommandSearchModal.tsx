import { useEffect, useRef, useState } from "react";
import {
  Search,
  X,
  Plus,
  Minus,
  ArrowRight,
  Utensils,
  Loader2,
  Clock,
} from "lucide-react";
import { suggestCatalog } from "../../api/catalog";
import type { CatalogSuggestResponse } from "../../types/catalog";
import ProductMedia from "./ProductMedia";

const RECENT_KEY = "flyck_recent_searches";
const POPULAR_SEARCHES = [
  "Amul",
  "Paneer",
  "Milk",
  "Eggs",
  "Peanut Butter",
  "Oats",
  "Rice",
  "Chips",
];

interface CommandSearchModalProps {
  open: boolean;
  storeId: number;
  getCartQty: (sku: string) => number;
  onClose: () => void;
  onSelectCategory: (catSlug: string, subSlug?: string) => void;
  onSelectSearchQuery: (query: string) => void;
  onSelectBrand: (brand: string) => void;
  onOpenProduct: (slugOrSku: string) => void;
  onUpdateCart: (sku: string, quantity: number, productName?: string) => void;
  onTurnIntoDish: (query: string) => void;
}

export default function CommandSearchModal({
  open,
  storeId,
  getCartQty,
  onClose,
  onSelectCategory,
  onSelectSearchQuery,
  onSelectBrand,
  onOpenProduct,
  onUpdateCart,
  onTurnIntoDish,
}: CommandSearchModalProps) {
  const inputRef = useRef<HTMLInputElement | null>(null);
  const [query, setQuery] = useState("");
  const [results, setResults] = useState<CatalogSuggestResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [recent, setRecent] = useState<string[]>(() => {
    try {
      const raw = localStorage.getItem(RECENT_KEY);
      return raw ? (JSON.parse(raw) as string[]) : [];
    } catch {
      return [];
    }
  });

  useEffect(() => {
    if (!open) return;
    window.setTimeout(() => inputRef.current?.focus(), 40);
    const onEsc = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onEsc);
    return () => window.removeEventListener("keydown", onEsc);
  }, [open, onClose]);

  useEffect(() => {
    if (!open) return;
    const trimmed = query.trim();
    if (!trimmed) return;
    const timer = window.setTimeout(() => {
      setLoading(true);
      suggestCatalog(storeId, trimmed)
        .then((res) => setResults(res))
        .catch(() => setResults(null))
        .finally(() => setLoading(false));
    }, 180);
    return () => window.clearTimeout(timer);
  }, [open, storeId, query]);

  if (!open) return null;

  const saveRecent = (term: string) => {
    const clean = term.trim();
    if (!clean) return;
    const next = [clean, ...recent.filter((r) => r.toLowerCase() !== clean.toLowerCase())].slice(0, 6);
    setRecent(next);
    try {
      localStorage.setItem(RECENT_KEY, JSON.stringify(next));
    } catch {
      // ignore storage errors
    }
  };

  const commitSearch = (term: string) => {
    saveRecent(term);
    onSelectSearchQuery(term);
    onClose();
  };

  return (
    <div className="fixed inset-0 z-50 flex items-start justify-center md:pt-16 bg-black/40">
      <div className="absolute inset-0" onClick={onClose} aria-hidden="true" />
      <div className="relative w-full h-full md:h-auto md:max-h-[80dvh] md:max-w-2xl apple-sheet-glass md:rounded-[18px] border flex flex-col overflow-hidden animate-apple-sheet">
        {/* Search Input Header */}
        <form
          onSubmit={(e) => {
            e.preventDefault();
            if (query.trim()) commitSearch(query);
          }}
          className="flex items-center gap-2.5 px-4 h-14 border-b apple-hairline shrink-0"
        >
          <Search className="w-4 h-4 text-[var(--flyck-text-secondary)] shrink-0" />
          <input
            ref={inputRef}
            value={query}
            onChange={(e) => {
              const next = e.target.value;
              setQuery(next);
              if (!next.trim()) {
                setResults(null);
                setLoading(false);
              }
            }}
            placeholder="Search milk, paneer, Amul, snacks..."
            className="flex-1 bg-transparent text-sm text-[var(--flyck-text)] placeholder:text-[var(--flyck-text-muted)] focus:outline-none"
          />
          {loading && (
            <Loader2 className="w-4 h-4 animate-spin text-[var(--flyck-text-secondary)]" />
          )}
          {query && (
            <button
              type="button"
              onClick={() => {
                setQuery("");
                setResults(null);
                setLoading(false);
              }}
              className="text-xs font-medium text-[var(--flyck-text-secondary)] hover:text-[var(--flyck-text)] cursor-pointer px-1.5"
            >
              Clear
            </button>
          )}
          <button
            type="button"
            onClick={onClose}
            aria-label="Close search"
            className="w-8 h-8 rounded-full bg-[var(--flyck-studio)] flex items-center justify-center text-[var(--flyck-text)] cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </form>

        {/* Scrollable Body */}
        <div className="flex-1 overflow-y-auto p-4 space-y-5">
          {!query.trim() ? (
            <>
              {recent.length > 0 && (
                <div className="space-y-2">
                  <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--flyck-text-secondary)] flex items-center gap-1.5">
                    <Clock className="w-3 h-3" /> Recent Searches
                  </div>
                  <div className="flex flex-wrap gap-2">
                    {recent.map((term) => (
                      <button
                        key={term}
                        type="button"
                        onClick={() => commitSearch(term)}
                        className="px-3 py-1.5 rounded-full bg-[var(--flyck-studio)] hover:bg-[var(--flyck-studio-hover)] text-xs font-medium text-[var(--flyck-text)] cursor-pointer"
                      >
                        {term}
                      </button>
                    ))}
                  </div>
                </div>
              )}

              <div className="space-y-2">
                <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--flyck-text-secondary)]">
                  Popular Right Now
                </div>
                <div className="flex flex-wrap gap-2">
                  {POPULAR_SEARCHES.map((term) => (
                    <button
                      key={term}
                      type="button"
                      onClick={() => setQuery(term)}
                      className="px-3 py-1.5 rounded-full border apple-hairline bg-[var(--flyck-surface)] hover:border-[var(--flyck-border-strong)] text-xs font-medium text-[var(--flyck-text)] cursor-pointer"
                    >
                      {term}
                    </button>
                  ))}
                </div>
              </div>
            </>
          ) : (
            <>
              {/* One-click Dish-to-Cart Escalation */}
              <button
                type="button"
                onClick={() => {
                  onTurnIntoDish(query.trim());
                  onClose();
                }}
                className="w-full p-3 rounded-[14px] bg-[var(--flyck-studio)] hover:bg-[var(--flyck-studio-hover)] flex items-center justify-between text-xs cursor-pointer"
              >
                <span className="inline-flex items-center gap-2 font-medium text-[var(--flyck-text)]">
                  <Utensils className="w-3.5 h-3.5 text-[var(--flyck-accent-text)]" />
                  Turn “{query.trim()}” into Dish-to-Cart ingredients
                </span>
                <ArrowRight className="w-3.5 h-3.5 text-[var(--flyck-text-secondary)]" />
              </button>

              {results && results.categories.length > 0 && (
                <div className="space-y-1.5">
                  <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--flyck-text-secondary)]">
                    Categories
                  </div>
                  <div className="flex flex-wrap gap-1.5">
                    {Array.from(
                      new Map(
                        results.categories.map((c) => [`${c.parentSlug}-${c.slug}`, c]),
                      ).values(),
                    ).map((c) => (
                      <button
                        key={`${c.parentSlug}-${c.slug}`}
                        type="button"
                        onClick={() => {
                          saveRecent(c.name);
                          onSelectCategory(c.parentSlug, c.slug);
                          onClose();
                        }}
                        className="px-3 py-1.5 rounded-full bg-[var(--flyck-studio)] text-xs font-medium text-[var(--flyck-text)] hover:border-[var(--accent-border-safe)] border apple-hairline cursor-pointer"
                      >
                        {c.name}
                      </button>
                    ))}
                  </div>
                </div>
              )}

              {results && results.brands.length > 0 && (
                <div className="space-y-1.5">
                  <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--flyck-text-secondary)]">
                    Brands
                  </div>
                  <div className="flex flex-wrap gap-1.5">
                    {results.brands.map((b) => (
                      <button
                        key={b}
                        type="button"
                        onClick={() => {
                          saveRecent(b);
                          onSelectBrand(b);
                          onClose();
                        }}
                        className="px-3 py-1.5 rounded-full border apple-hairline bg-[var(--flyck-surface)] text-xs font-medium text-[var(--flyck-text)] cursor-pointer"
                      >
                        {b}
                      </button>
                    ))}
                  </div>
                </div>
              )}

              {results && results.products.length > 0 ? (
                <div className="space-y-1.5">
                  <div className="flex items-center justify-between">
                    <span className="text-[11px] font-semibold uppercase tracking-wide text-[var(--flyck-text-secondary)]">
                      Top Matches
                    </span>
                    <button
                      type="button"
                      onClick={() => commitSearch(query)}
                      className="text-xs font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                    >
                      View all results →
                    </button>
                  </div>
                  <div className="divide-y apple-hairline">
                    {results.products.map((item) => {
                      const qty = getCartQty(item.sku);
                      return (
                        <div
                          key={item.sku}
                          className="py-2.5 flex items-center justify-between gap-3"
                        >
                          <div
                            onClick={() => {
                              saveRecent(query);
                              onOpenProduct(item.slug || item.sku);
                              onClose();
                            }}
                            className="flex items-center gap-3 min-w-0 flex-1 cursor-pointer"
                          >
                            <div className="w-11 h-11 rounded-[8px] overflow-hidden shrink-0">
                              <ProductMedia
                                imageKey={item.imageKey}
                                imageUrl={item.imageUrl}
                                categorySlug={item.categorySlug}
                                alt={item.name}
                                size={88}
                                imgClassName="p-1"
                                iconSizeClass="w-5 h-5"
                              />
                            </div>
                            <div className="min-w-0">
                              <div className="text-[13px] font-semibold text-[var(--flyck-text)] truncate">
                                {item.name}
                              </div>
                              <div className="text-[11px] text-[var(--flyck-text-secondary)] tabular-nums">
                                {item.packSizeDisplay ?? item.unit} • ₹{Number(item.sellingPrice).toFixed(0)}
                                {Number(item.mrp) > Number(item.sellingPrice) && (
                                  <span className="ml-1.5 line-through text-[var(--flyck-text-muted)]">
                                    ₹{Number(item.mrp).toFixed(0)}
                                  </span>
                                )}
                              </div>
                            </div>
                          </div>

                          {item.availableStock <= 0 ? (
                            <span className="text-[11px] text-[var(--flyck-text-muted)]">
                              Sold out
                            </span>
                          ) : qty === 0 ? (
                            <button
                              type="button"
                              onClick={() =>
                                onUpdateCart(item.sku, 1, item.name)
                              }
                              className="btn-tactile h-8 px-3 rounded-full border border-[var(--accent-border-safe)] text-[var(--flyck-accent-text)] text-xs font-semibold cursor-pointer shrink-0"
                            >
                              + Add
                            </button>
                          ) : (
                            <div className="h-8 inline-flex items-center gap-1.5 px-1.5 rounded-full apple-btn-primary shrink-0">
                              <button
                                type="button"
                                onClick={() => onUpdateCart(item.sku, qty - 1)}
                                className="w-6 h-6 flex items-center justify-center cursor-pointer"
                              >
                                <Minus className="w-3 h-3" />
                              </button>
                              <span className="text-xs font-bold tabular-nums min-w-[14px] text-center">
                                {qty}
                              </span>
                              <button
                                type="button"
                                disabled={qty >= item.availableStock}
                                onClick={() => onUpdateCart(item.sku, qty + 1)}
                                className="w-6 h-6 flex items-center justify-center cursor-pointer disabled:opacity-40"
                              >
                                <Plus className="w-3 h-3" />
                              </button>
                            </div>
                          )}
                        </div>
                      );
                    })}
                  </div>
                </div>
              ) : (
                !loading && (
                  <div className="py-10 text-center text-sm text-[var(--flyck-text-secondary)]">
                    No direct matches found for “{query}”. Try Dish-to-Cart above.
                  </div>
                )
              )}
            </>
          )}
        </div>
      </div>
    </div>
  );
}

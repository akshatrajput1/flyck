import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent, type RefObject } from "react";
import { motion } from "motion/react";
import { Search, X, Plus, Minus, Utensils, Loader2, Clock } from "lucide-react";
import { suggestCatalog } from "../../api/catalog";
import type { CatalogSuggestResponse } from "../../types/catalog";
import { formatINR } from "../../lib/format";
import { useSearchShortcutLabel } from "../../lib/platform";
import { GenieDialog, Pressable, spring } from "../../motion";
import ProductMedia from "./ProductMedia";

const RECENT_KEY = "flyck_recent_searches";
const POPULAR_SEARCHES = ["Amul", "Paneer", "Milk", "Eggs", "Peanut Butter", "Oats", "Rice", "Chips"];

function readRecent(): string[] {
  try {
    const raw = localStorage.getItem(RECENT_KEY);
    const parsed = raw ? (JSON.parse(raw) as unknown) : [];
    return Array.isArray(parsed) ? parsed.filter((v): v is string => typeof v === "string") : [];
  } catch {
    return [];
  }
}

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
  /** The element that opened the search, so the dialog grows out of it. */
  originRef?: RefObject<HTMLElement | null>;
}

function Kbd({ children }: { children: string }) {
  return (
    <kbd className="inline-flex h-5 min-w-5 items-center justify-center whitespace-nowrap rounded-[6px] bg-[var(--surface-3)] px-1.5 font-sans text-[11px] font-medium text-[var(--ink-secondary)]">
      {children}
    </kbd>
  );
}

const chipClass =
  "inline-flex h-10 shrink-0 cursor-pointer items-center whitespace-nowrap rounded-full bg-[var(--surface-3)] px-4 text-[13px] font-medium text-[var(--ink-primary)] transition-colors hover:bg-[var(--brand-soft)]";

export default function CommandSearchModal(props: CommandSearchModalProps) {
  const { open, onClose, originRef } = props;
  return (
    <GenieDialog
      open={open}
      onClose={onClose}
      originRef={originRef}
      label="Search products"
      className="flex h-[100dvh] w-screen flex-col overflow-hidden bg-[var(--surface-2)] md:h-auto md:max-h-[78dvh] md:w-[42rem] md:max-w-[calc(100vw-2rem)] md:rounded-[24px]"
    >
      <SearchPanel {...props} />
    </GenieDialog>
  );
}

function SearchPanel({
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
  const listId = useId();
  const shortcut = useSearchShortcutLabel();
  const [query, setQuery] = useState("");
  const [results, setResults] = useState<CatalogSuggestResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [active, setActive] = useState(0);
  const [recent, setRecent] = useState<string[]>(readRecent);
  const scrollRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    const trimmed = query.trim();
    if (!trimmed) return;
    const timer = window.setTimeout(() => {
      setLoading(true);
      suggestCatalog(storeId, trimmed)
        .then((res) => {
          setResults(res);
          setActive(0);
        })
        .catch(() => setResults(null))
        .finally(() => setLoading(false));
    }, 180);
    return () => window.clearTimeout(timer);
  }, [storeId, query]);

  const products = useMemo(() => results?.products ?? [], [results]);
  const hasQuery = query.trim().length > 0;

  const saveRecent = (term: string) => {
    const clean = term.trim();
    if (!clean) return;
    const next = [clean, ...recent.filter((r) => r.toLowerCase() !== clean.toLowerCase())].slice(0, 6);
    setRecent(next);
    try {
      localStorage.setItem(RECENT_KEY, JSON.stringify(next));
    } catch {
      // storage unavailable: recents just won't persist
    }
  };

  const commitSearch = (term: string) => {
    saveRecent(term);
    onSelectSearchQuery(term);
    onClose();
  };

  const openProduct = (index: number) => {
    const item = products[index];
    if (!item) return;
    saveRecent(query);
    onOpenProduct(item.slug || item.sku);
    onClose();
  };

  const onKeyDown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.nativeEvent.isComposing || event.keyCode === 229) return;
    if (event.key === "ArrowDown" && products.length > 0) {
      event.preventDefault();
      setActive((i) => (i + 1) % products.length);
    } else if (event.key === "ArrowUp" && products.length > 0) {
      event.preventDefault();
      setActive((i) => (i - 1 + products.length) % products.length);
    } else if (event.key === "Enter") {
      event.preventDefault();
      if (!hasQuery) return;
      if (products.length > 0 && !loading) openProduct(active);
      else commitSearch(query);
    }
  };

  useEffect(() => {
    scrollRef.current
      ?.querySelector<HTMLElement>('[data-active="true"]')
      ?.scrollIntoView({ block: "nearest" });
  }, [active]);

  return (
    <>
      <div className="flex h-16 shrink-0 items-center gap-3 px-4">
        <Search className="h-4 w-4 shrink-0 text-[var(--ink-secondary)]" aria-hidden="true" />
        <input
          autoFocus
          role="combobox"
          aria-expanded={hasQuery && products.length > 0}
          aria-controls={listId}
          aria-label="Search products"
          value={query}
          onKeyDown={onKeyDown}
          onChange={(e) => {
            const next = e.target.value;
            setQuery(next);
            if (!next.trim()) {
              setResults(null);
              setLoading(false);
            }
          }}
          placeholder="Search milk, paneer, Amul, snacks"
          className="h-11 min-w-0 flex-1 bg-transparent text-base text-[var(--ink-primary)] placeholder:text-[var(--ink-muted)] focus:outline-none"
        />
        {loading && <Loader2 className="h-4 w-4 shrink-0 animate-spin text-[var(--ink-secondary)]" />}
        {query && (
          <button
            type="button"
            onClick={() => {
              setQuery("");
              setResults(null);
              setLoading(false);
            }}
            className="h-11 shrink-0 cursor-pointer whitespace-nowrap px-2 text-sm font-medium text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
          >
            Clear
          </button>
        )}
        <Pressable
          onClick={onClose}
          aria-label="Close search"
          className="flex h-11 w-11 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)]"
        >
          <X className="h-4 w-4" />
        </Pressable>
      </div>

      <div ref={scrollRef} className="min-h-0 flex-1 space-y-5 overflow-y-auto overscroll-contain px-4 pb-4">
        {!hasQuery ? (
          <>
            {recent.length > 0 && (
              <section className="space-y-2.5" aria-label="Recent searches">
                <h3 className="flex items-center gap-1.5 text-[13px] font-medium text-[var(--ink-secondary)]">
                  <Clock className="h-3.5 w-3.5" /> Recent
                </h3>
                <div className="flex flex-wrap gap-2">
                  {recent.map((term) => (
                    <button key={term} type="button" onClick={() => commitSearch(term)} className={chipClass}>
                      {term}
                    </button>
                  ))}
                </div>
              </section>
            )}
            <section className="space-y-2.5" aria-label="Suggested searches">
              <h3 className="text-[13px] font-medium text-[var(--ink-secondary)]">Try searching for</h3>
              <div className="flex flex-wrap gap-2">
                {POPULAR_SEARCHES.map((term) => (
                  <button key={term} type="button" onClick={() => setQuery(term)} className={chipClass}>
                    {term}
                  </button>
                ))}
              </div>
            </section>
          </>
        ) : (
          <>
            <button
              type="button"
              onClick={() => {
                onTurnIntoDish(query.trim());
                onClose();
              }}
              className="flex min-h-[44px] w-full cursor-pointer items-center gap-2.5 rounded-[14px] bg-[var(--brand-soft)] px-3.5 py-2.5 text-left text-sm font-medium text-[var(--brand-ink)] transition-colors hover:bg-[var(--surface-3)]"
            >
              <Utensils className="h-4 w-4 shrink-0" />
              <span className="min-w-0 truncate">Get the ingredients for “{query.trim()}”</span>
            </button>

            {results && results.categories.length > 0 && (
              <section className="space-y-2.5" aria-label="Categories">
                <h3 className="text-[13px] font-medium text-[var(--ink-secondary)]">Aisles</h3>
                <div className="flex flex-wrap gap-2">
                  {Array.from(
                    new Map(results.categories.map((c) => [`${c.parentSlug}-${c.slug}`, c]))
                      .values(),
                  ).map((c) => (
                    <button
                      key={`${c.parentSlug}-${c.slug}`}
                      type="button"
                      onClick={() => {
                        saveRecent(c.name);
                        onSelectCategory(c.parentSlug, c.slug);
                        onClose();
                      }}
                      className={chipClass}
                    >
                      {c.name}
                    </button>
                  ))}
                </div>
              </section>
            )}

            {results && results.brands.length > 0 && (
              <section className="space-y-2.5" aria-label="Brands">
                <h3 className="text-[13px] font-medium text-[var(--ink-secondary)]">Brands</h3>
                <div className="flex flex-wrap gap-2">
                  {results.brands.map((b) => (
                    <button
                      key={b}
                      type="button"
                      onClick={() => {
                        saveRecent(b);
                        onSelectBrand(b);
                        onClose();
                      }}
                      className={chipClass}
                    >
                      {b}
                    </button>
                  ))}
                </div>
              </section>
            )}

            {products.length > 0 ? (
              <section aria-label="Top matches">
                <div className="mb-1.5 flex items-center justify-between">
                  <h3 className="text-[13px] font-medium text-[var(--ink-secondary)]">Top matches</h3>
                  <button
                    type="button"
                    onClick={() => commitSearch(query)}
                    className="h-11 cursor-pointer whitespace-nowrap px-1 text-[13px] font-semibold text-[var(--brand-ink)]"
                  >
                    See all results
                  </button>
                </div>
                <div id={listId} role="listbox" aria-label="Matching products" className="-mx-1">
                  {products.map((item, index) => {
                    const qty = getCartQty(item.sku);
                    const isActive = index === active;
                    const price = Number(item.sellingPrice);
                    const mrp = Number(item.mrp);
                    const sold = item.availableStock <= 0;
                    return (
                      <div
                        key={item.sku}
                        role="option"
                        aria-selected={isActive}
                        data-active={isActive}
                        onMouseEnter={() => setActive(index)}
                        className="relative flex items-center gap-2 rounded-[14px] px-1 py-1"
                      >
                        {isActive && (
                          <motion.div
                            layoutId={`${listId}-active`}
                            transition={spring.snap}
                            className="absolute inset-0 rounded-[14px] bg-[var(--surface-3)]"
                          />
                        )}
                        <button
                          type="button"
                          tabIndex={-1}
                          onClick={() => openProduct(index)}
                          className="relative flex min-h-[52px] min-w-0 flex-1 cursor-pointer items-center gap-3 rounded-[12px] px-1.5 text-left"
                        >
                          <span className="block h-11 w-11 shrink-0 overflow-hidden rounded-[8px]">
                            <ProductMedia
                              imageKey={item.imageKey}
                              imageUrl={item.imageUrl}
                              categorySlug={item.categorySlug}
                              alt={item.name}
                              size={88}
                              imgClassName="p-1"
                              iconSizeClass="w-5 h-5"
                            />
                          </span>
                          <span className="min-w-0 flex-1">
                            <span className="block truncate text-sm font-semibold text-[var(--ink-primary)]">
                              {item.name}
                            </span>
                            <span className="mt-0.5 flex items-center gap-2">
                              <span className="inline-flex h-5 shrink-0 items-center whitespace-nowrap rounded-full bg-[var(--surface-3)] px-2 text-[11px] font-medium text-[var(--ink-secondary)]">
                                {item.packSizeDisplay ?? item.unit}
                              </span>
                              <span className="num-slashed whitespace-nowrap text-[13px] font-semibold text-[var(--ink-primary)]">
                                {formatINR(price, 0)}
                              </span>
                              {mrp > price && (
                                <span className="num-slashed whitespace-nowrap text-[11px] text-[var(--ink-muted)] line-through">
                                  {formatINR(mrp, 0)}
                                </span>
                              )}
                            </span>
                          </span>
                        </button>

                        <div className="relative shrink-0">
                          {sold ? (
                            <span className="px-2 text-xs text-[var(--ink-muted)]">Sold out</span>
                          ) : qty === 0 ? (
                            <Pressable
                              tabIndex={-1}
                              onClick={() => onUpdateCart(item.sku, 1, item.name)}
                              aria-label={`Add ${item.name} to bag`}
                              className="inline-flex h-11 min-w-[44px] cursor-pointer items-center gap-1 whitespace-nowrap rounded-full bg-[var(--brand-soft)] px-4 text-[13px] font-bold text-[var(--brand-ink)]"
                            >
                              <Plus className="h-3.5 w-3.5" strokeWidth={2.5} /> Add
                            </Pressable>
                          ) : (
                            <div className="inline-flex h-11 items-center rounded-full bg-[var(--brand-soft)] text-[var(--brand-ink)]">
                              <Pressable
                                tabIndex={-1}
                                onClick={() => onUpdateCart(item.sku, qty - 1)}
                                aria-label={`Decrease quantity of ${item.name}`}
                                className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full"
                              >
                                <Minus className="h-3.5 w-3.5" strokeWidth={2.5} />
                              </Pressable>
                              <span className="num-slashed min-w-[18px] text-center text-[13px] font-bold">{qty}</span>
                              <Pressable
                                tabIndex={-1}
                                disabled={qty >= item.availableStock}
                                onClick={() => onUpdateCart(item.sku, qty + 1)}
                                aria-label={`Increase quantity of ${item.name}`}
                                className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full disabled:opacity-40"
                              >
                                <Plus className="h-3.5 w-3.5" strokeWidth={2.5} />
                              </Pressable>
                            </div>
                          )}
                        </div>
                      </div>
                    );
                  })}
                </div>
              </section>
            ) : (
              !loading && (
                <p className="py-10 text-center text-sm text-[var(--ink-secondary)]">
                  Nothing matches “{query.trim()}”. Try a shorter word, or get its ingredients above.
                </p>
              )
            )}
          </>
        )}
      </div>

      <div className="hidden shrink-0 items-center gap-4 bg-[var(--surface-3)] px-4 py-2.5 text-xs text-[var(--ink-secondary)] md:flex">
        <span className="flex items-center gap-1.5">
          <Kbd>↑</Kbd>
          <Kbd>↓</Kbd> move
        </span>
        <span className="flex items-center gap-1.5">
          <Kbd>Enter</Kbd> open
        </span>
        <span className="flex items-center gap-1.5">
          <Kbd>Esc</Kbd> close
        </span>
        <span className="ml-auto flex items-center gap-1.5">
          <Kbd>{shortcut}</Kbd> anywhere
        </span>
      </div>
    </>
  );
}

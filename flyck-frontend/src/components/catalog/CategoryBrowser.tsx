import { useCallback, useEffect, useRef, useState } from "react";
import { ArrowLeft, Loader2, SearchX } from "lucide-react";
import { fetchProducts } from "../../api/catalog";
import ProductCard from "./ProductCard";
import SkeletonFade from "../ui/SkeletonFade";
import { useFlipList } from "../ui/useFlipList";
import { tintClassFor } from "./categoryVisuals";
import { CountUp, Pressable, SegmentedTabs } from "../../motion";
import type {
  CatalogProductCard,
  CategoryDepartment,
} from "../../types/catalog";

interface CategoryBrowserProps {
  storeId: number;
  /** Incremented when a live store inventory event arrives; forces a re-fetch. */
  refreshToken?: number;
  departments: CategoryDepartment[];
  initialCategorySlug: string;
  initialSubCategorySlug?: string;
  initialQuery?: string;
  initialBrand?: string;
  getCartQty: (sku: string) => number;
  onUpdateCart: (
    sku: string,
    quantity: number,
    productName?: string,
    batchId?: number,
  ) => void;
  onOpenDetail: (slugOrSku: string, originRect?: DOMRect | null) => void;
  onBackHome: () => void;
}

type FilterTab = "ALL" | "VEG" | "PROTEIN" | "OFFER";

const FILTER_TABS: Array<{ id: FilterTab; label: string }> = [
  { id: "ALL", label: "All" },
  { id: "VEG", label: "Veg" },
  { id: "PROTEIN", label: "High protein" },
  { id: "OFFER", label: "On offer" },
];

const selectClass =
  "h-11 cursor-pointer rounded-full bg-[var(--surface-3)] px-4 text-[13px] font-medium text-[var(--ink-primary)] transition-colors hover:bg-[var(--brand-soft)]";

export default function CategoryBrowser({
  storeId,
  refreshToken = 0,
  departments,
  initialCategorySlug,
  initialSubCategorySlug = "ALL",
  initialQuery = "",
  initialBrand = "ALL",
  getCartQty,
  onUpdateCart,
  onOpenDetail,
  onBackHome,
}: CategoryBrowserProps) {
  const categorySlug = initialCategorySlug;
  const [subSlug, setSubSlug] = useState(initialSubCategorySlug);
  const [query, setQuery] = useState(initialQuery);
  const [brand, setBrand] = useState(initialBrand);
  const [filterTab, setFilterTab] = useState<FilterTab>("ALL");
  const [sort, setSort] = useState("relevance");

  const [items, setItems] = useState<CatalogProductCard[]>([]);
  const [availableBrands, setAvailableBrands] = useState<string[]>([]);
  const [totalElements, setTotalElements] = useState(0);
  const [page, setPage] = useState(0);
  const [hasNext, setHasNext] = useState(false);
  const [loading, setLoading] = useState(true);
  const [loadingMore, setLoadingMore] = useState(false);
  const sentinelRef = useRef<HTMLDivElement | null>(null);

  const activeDept = departments.find((d) => d.slug === categorySlug);
  const dietary = filterTab === "VEG" ? "VEG" : undefined;
  const highProtein = filterTab === "PROTEIN" ? true : undefined;
  const hasDiscount = filterTab === "OFFER" ? true : undefined;

  const flipKey = `${sort}|${filterTab}|${subSlug}|${brand}|${items.map((i) => i.sku).join(",")}`;
  const gridRef = useFlipList<HTMLDivElement>(flipKey);

  const loadPage = useCallback(
    async (nextPage: number, append: boolean) => {
      if (append) {
        setLoadingMore(true);
      } else {
        setLoading(true);
      }
      try {
        const res = await fetchProducts({
          storeId,
          page: nextPage,
          size: 24,
          category: categorySlug === "ALL" ? undefined : categorySlug,
          subCategory: subSlug === "ALL" ? undefined : subSlug,
          brand: brand === "ALL" ? undefined : brand,
          dietary,
          hasDiscount,
          highProtein,
          sort,
          q: query || undefined,
        });
        setItems((prev) => (append ? [...prev, ...res.content] : res.content));
        setAvailableBrands(res.availableBrands);
        setTotalElements(res.totalElements);
        setPage(res.page);
        setHasNext(res.hasNext);
      } finally {
        setLoading(false);
        setLoadingMore(false);
      }
    },
    [storeId, categorySlug, subSlug, brand, dietary, hasDiscount, highProtein, sort, query],
  );

  useEffect(() => {
    let active = true;
    fetchProducts({
      storeId,
      page: 0,
      size: 24,
      category: categorySlug === "ALL" ? undefined : categorySlug,
      subCategory: subSlug === "ALL" ? undefined : subSlug,
      brand: brand === "ALL" ? undefined : brand,
      dietary,
      hasDiscount,
      highProtein,
      sort,
      q: query || undefined,
    })
      .then((res) => {
        if (!active) return;
        setItems(res.content);
        setAvailableBrands(res.availableBrands);
        setTotalElements(res.totalElements);
        setPage(res.page);
        setHasNext(res.hasNext);
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => {
      active = false;
    };
  }, [storeId, refreshToken, categorySlug, subSlug, brand, dietary, hasDiscount, highProtein, sort, query]);

  useEffect(() => {
    if (!hasNext || loading || loadingMore) return;
    const node = sentinelRef.current;
    if (!node) return;
    const observer = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          void loadPage(page + 1, true);
        }
      },
      { rootMargin: "240px" },
    );
    observer.observe(node);
    return () => observer.disconnect();
  }, [hasNext, loading, loadingMore, page, loadPage]);

  const subCategories = activeDept?.subCategories ?? [];
  const filtersActive = Boolean(query) || brand !== "ALL" || filterTab !== "ALL" || subSlug !== "ALL";

  const resetFilters = () => {
    setQuery("");
    setBrand("ALL");
    setFilterTab("ALL");
    setSubSlug("ALL");
  };

  const gridSkeleton = (
    <div className="grid grid-cols-2 gap-3 md:grid-cols-3 lg:grid-cols-4 xl:grid-cols-5">
      {Array.from({ length: 10 }).map((_, idx) => (
        <div key={idx} className="space-y-3 rounded-[20px] bg-[var(--surface-1)] p-3" style={{ boxShadow: "var(--rim), var(--shadow-card)" }}>
          <div className="flyck-skeleton aspect-square w-full rounded-[12px]" />
          <div className="flyck-skeleton h-3 w-1/2 rounded-full" />
          <div className="flyck-skeleton h-4 w-5/6 rounded-full" />
          <div className="flyck-skeleton h-11 w-full rounded-full" />
        </div>
      ))}
    </div>
  );

  const title = query
    ? `Results for “${query}”`
    : activeDept
      ? activeDept.name
      : "All essentials";

  return (
    <div className="mx-auto max-w-[1440px] space-y-4 px-4 py-4 sm:px-6">
      {/* Tinted header: the department's own colour, so the page feels like the aisle. */}
      <header
        className={`flex flex-wrap items-center justify-between gap-3 rounded-[24px] px-4 py-4 sm:px-6 ${tintClassFor(categorySlug)}`}
      >
        <div className="flex min-w-0 items-center gap-3">
          <Pressable
            onClick={onBackHome}
            aria-label="Back to home"
            className="flex h-11 w-11 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--surface-2)] text-[var(--ink-primary)]"
          >
            <ArrowLeft className="h-4 w-4" />
          </Pressable>
          <div className="min-w-0">
            <h1 className="font-display truncate text-xl font-bold text-[var(--ink-primary)] sm:text-2xl">{title}</h1>
            <p className="num-slashed text-[13px] text-[var(--ink-secondary)]">
              <CountUp value={totalElements} /> {totalElements === 1 ? "product" : "products"}
              {brand !== "ALL" ? ` from ${brand}` : ""}
            </p>
          </div>
        </div>

        {filtersActive && (
          <Pressable
            onClick={resetFilters}
            className="h-11 cursor-pointer whitespace-nowrap rounded-full bg-[var(--surface-2)] px-5 text-[13px] font-semibold text-[var(--ink-primary)]"
          >
            Clear filters
          </Pressable>
        )}
      </header>

      <div className="flex items-start gap-3 sm:gap-5">
        {subCategories.length > 0 && (
          <aside
            aria-label="Sub-categories"
            style={{ boxShadow: "var(--rim), var(--shadow-card)" }}
            className="sticky top-[72px] max-h-[calc(100dvh-100px)] w-[84px] shrink-0 space-y-1 overflow-y-auto rounded-[20px] bg-[var(--surface-1)] p-2 sm:w-48"
          >
            {[{ slug: "ALL", name: "All", skuCount: activeDept?.skuCount ?? 0 }, ...subCategories].map((sc) => {
              const active = subSlug === sc.slug;
              return (
                <button
                  key={sc.slug}
                  type="button"
                  aria-current={active ? "true" : undefined}
                  onClick={() => setSubSlug(sc.slug)}
                  className={`btn-tactile flex min-h-[44px] w-full cursor-pointer flex-col items-center justify-center rounded-[12px] px-2 py-2 text-center text-xs leading-tight transition-colors sm:flex-row sm:justify-between sm:text-left ${
                    active
                      ? "bg-[var(--brand-soft)] font-semibold text-[var(--brand-ink)]"
                      : "font-medium text-[var(--ink-secondary)] hover:bg-[var(--surface-3)]"
                  }`}
                >
                  <span className="min-w-0 break-words">{sc.name}</span>
                  <span className="num-slashed mt-0.5 text-[11px] opacity-70 sm:ml-2 sm:mt-0">{sc.skuCount}</span>
                </button>
              );
            })}
          </aside>
        )}

        <div className="min-w-0 flex-1 space-y-4">
          {/* Sticky filter bar sits just under the navbar. */}
          <div className="sticky top-[60px] z-20 -mx-1 flex flex-wrap items-center gap-2 bg-[var(--surface-glass-nav)] px-1 py-2 backdrop-blur-md">
            <div className="max-w-full overflow-x-auto">
              <SegmentedTabs
                label="Filter products"
                value={filterTab}
                onChange={(id) => setFilterTab(id as FilterTab)}
                tabs={FILTER_TABS}
              />
            </div>

            <div className="ml-auto flex items-center gap-2">
              {availableBrands.length > 0 && (
                <select
                  aria-label="Filter by brand"
                  value={brand}
                  onChange={(e) => setBrand(e.target.value)}
                  className={selectClass}
                >
                  <option value="ALL">All brands</option>
                  {availableBrands.map((b) => (
                    <option key={b} value={b}>
                      {b}
                    </option>
                  ))}
                </select>
              )}

              <select
                aria-label="Sort products"
                value={sort}
                onChange={(e) => setSort(e.target.value)}
                className={selectClass}
              >
                <option value="relevance">Sort: Relevance</option>
                <option value="price_asc">Price: Low to high</option>
                <option value="price_desc">Price: High to low</option>
                <option value="discount_desc">Biggest discount</option>
                <option value="protein_per_rupee">Protein per rupee</option>
              </select>
            </div>
          </div>

          <SkeletonFade loading={loading} skeleton={gridSkeleton}>
            {items.length === 0 ? (
              <div
                className="flex flex-col items-center gap-3 rounded-[20px] bg-[var(--surface-1)] px-6 py-14 text-center"
                style={{ boxShadow: "var(--rim), var(--shadow-card)" }}
              >
                <span className="flex h-12 w-12 items-center justify-center rounded-full bg-[var(--brand-soft)] text-[var(--brand-ink)]">
                  <SearchX className="h-5 w-5" />
                </span>
                <div className="space-y-1">
                  <p className="text-base font-semibold text-[var(--ink-primary)]">Nothing matches these filters</p>
                  <p className="text-sm text-[var(--ink-secondary)]">
                    Loosen a filter or clear them all to see everything in this aisle.
                  </p>
                </div>
                {filtersActive && (
                  <Pressable
                    onClick={resetFilters}
                    className="apple-btn-primary h-11 cursor-pointer whitespace-nowrap rounded-full px-6 text-sm font-bold"
                  >
                    Clear filters
                  </Pressable>
                )}
              </div>
            ) : (
              <>
                <div
                  ref={gridRef}
                  className="grid grid-cols-2 gap-3 md:grid-cols-3 lg:grid-cols-4 xl:grid-cols-5"
                >
                  {items.map((product) => (
                    <ProductCard
                      key={product.sku}
                      product={product}
                      getCartQty={getCartQty}
                      onUpdateCart={onUpdateCart}
                      onOpenDetail={onOpenDetail}
                    />
                  ))}
                </div>

                <div ref={sentinelRef} className="flex justify-center py-6">
                  {loadingMore && (
                    <div className="inline-flex items-center gap-2 text-sm text-[var(--ink-secondary)]">
                      <Loader2 className="h-4 w-4 animate-spin" /> Loading more
                    </div>
                  )}
                </div>
              </>
            )}
          </SkeletonFade>
        </div>
      </div>
    </div>
  );
}

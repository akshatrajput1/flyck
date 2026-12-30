import { useCallback, useEffect, useRef, useState } from "react";
import { ArrowLeft, Loader2 } from "lucide-react";
import { fetchProducts } from "../../api/catalog";
import ProductCard from "./ProductCard";
import SlidingTabs from "../ui/SlidingTabs";
import SkeletonFade from "../ui/SkeletonFade";
import AnimatedNumber from "../ui/AnimatedNumber";
import { useFlipList } from "../ui/useFlipList";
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

  const gridSkeleton = (
    <div className="grid grid-cols-2 md:grid-cols-3 lg:grid-cols-4 xl:grid-cols-5 gap-3">
      {Array.from({ length: 10 }).map((_, idx) => (
        <div key={idx} className="apple-card rounded-[20px] p-3 space-y-3">
          <div className="flyck-skeleton rounded-[8px] aspect-square w-full" />
          <div className="flyck-skeleton h-3 w-1/2 rounded-full" />
          <div className="flyck-skeleton h-4 w-5/6 rounded-full" />
          <div className="flyck-skeleton h-9 w-full rounded-full" />
        </div>
      ))}
    </div>
  );

  return (
    <div className="max-w-[1440px] mx-auto px-4 sm:px-6 py-4 space-y-4">
      {/* Header Row */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3 min-w-0">
          <button
            type="button"
            onClick={onBackHome}
            className="btn-tactile w-9 h-9 rounded-full bg-[var(--surface-3)] hover:bg-[var(--flyck-studio-hover)] flex items-center justify-center text-[var(--ink-primary)] cursor-pointer shrink-0"
            aria-label="Back to home"
          >
            <ArrowLeft className="w-4 h-4" />
          </button>
          <div className="min-w-0">
            <h1 className="font-display text-xl sm:text-2xl font-bold text-[var(--ink-primary)] truncate">
              {query
                ? `Results for “${query}”`
                : activeDept
                  ? activeDept.name
                  : "All Essentials"}
            </h1>
            <p className="text-xs text-[var(--ink-secondary)] tabular-nums">
              <AnimatedNumber value={totalElements} /> SKUs available
              {brand !== "ALL" ? ` • Brand: ${brand}` : ""}
            </p>
          </div>
        </div>

        {(query || brand !== "ALL") && (
          <button
            type="button"
            onClick={() => {
              setQuery("");
              setBrand("ALL");
            }}
            className="btn-tactile px-3 py-1 rounded-full bg-[var(--surface-3)] text-xs font-semibold text-[var(--ink-primary)] cursor-pointer"
          >
            Clear filters
          </button>
        )}
      </div>

      {/* Split Layout: Sticky Subcategory Rail + FLIP-animated Grid */}
      <div className="flex gap-3 sm:gap-5 items-start">
        {subCategories.length > 0 && (
          <aside className="sticky top-[72px] w-[76px] sm:w-44 shrink-0 apple-card rounded-[20px] p-2 space-y-1 max-h-[calc(100dvh-100px)] overflow-y-auto">
            <button
              type="button"
              onClick={() => setSubSlug("ALL")}
              className={`btn-tactile w-full text-center sm:text-left px-2 py-2 rounded-[12px] text-[11px] sm:text-xs font-semibold cursor-pointer ${
                subSlug === "ALL"
                  ? "bg-[var(--accent)] text-[var(--accent-ink)]"
                  : "text-[var(--ink-secondary)] hover:bg-[var(--surface-3)]"
              }`}
            >
              All ({activeDept?.skuCount ?? 0})
            </button>
            {subCategories.map((sc) => {
              const active = subSlug === sc.slug;
              return (
                <button
                  key={sc.slug}
                  type="button"
                  onClick={() => setSubSlug(sc.slug)}
                  className={`btn-tactile w-full text-center sm:text-left px-2 py-2 rounded-[12px] text-[10px] sm:text-xs font-medium leading-tight cursor-pointer ${
                    active
                      ? "bg-[var(--accent)] text-[var(--accent-ink)] font-semibold"
                      : "text-[var(--ink-secondary)] hover:bg-[var(--surface-3)]"
                  }`}
                >
                  {sc.name}
                  <span className="hidden sm:inline opacity-65 ml-1 tabular-nums">
                    ({sc.skuCount})
                  </span>
                </button>
              );
            })}
          </aside>
        )}

        <div className="flex-1 min-w-0 space-y-4">
          {/* Top Bar: Sliding Filter Tabs + Brand + Sort */}
          <div className="flex flex-wrap items-center gap-2">
            <div className="overflow-x-auto apple-snap-x">
              <SlidingTabs<FilterTab>
                ariaLabel="Filter products"
                activeId={filterTab}
                onChange={setFilterTab}
                items={[
                  { id: "ALL", label: "All" },
                  { id: "VEG", label: "Veg" },
                  { id: "PROTEIN", label: "High Protein" },
                  { id: "OFFER", label: "On Offer" },
                ]}
              />
            </div>

            <div className="flex items-center gap-2 ml-auto">
              {availableBrands.length > 0 && (
                <select
                  aria-label="Filter by brand"
                  value={brand}
                  onChange={(e) => setBrand(e.target.value)}
                  className="h-9 px-3 rounded-full text-xs font-medium bg-[var(--surface-1)] text-[var(--ink-primary)] border border-[var(--border-subtle)] cursor-pointer"
                >
                  <option value="ALL">All Brands</option>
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
                className="h-9 px-3 rounded-full text-xs font-medium bg-[var(--surface-1)] text-[var(--ink-primary)] border border-[var(--border-subtle)] cursor-pointer"
              >
                <option value="relevance">Sort: Relevance</option>
                <option value="price_asc">Price: Low to High</option>
                <option value="price_desc">Price: High to Low</option>
                <option value="discount_desc">Highest Discount</option>
                <option value="protein_per_rupee">Protein per ₹</option>
              </select>
            </div>
          </div>

          <SkeletonFade loading={loading} skeleton={gridSkeleton}>
            {items.length === 0 ? (
              <div className="apple-card rounded-[20px] p-12 text-center space-y-2">
                <div className="text-base font-semibold text-[var(--ink-primary)]">
                  No products match your filters
                </div>
                <p className="text-xs text-[var(--ink-secondary)]">
                  Try clearing brand, dietary, or search filters to view more items.
                </p>
              </div>
            ) : (
              <>
                <div
                  ref={gridRef}
                  className="grid grid-cols-2 md:grid-cols-3 lg:grid-cols-4 xl:grid-cols-5 gap-3"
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

                <div ref={sentinelRef} className="py-6 flex justify-center">
                  {loadingMore && (
                    <div className="inline-flex items-center gap-2 text-xs text-[var(--ink-secondary)]">
                      <Loader2 className="w-4 h-4 animate-spin" /> Loading more…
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

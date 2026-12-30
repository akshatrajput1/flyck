import { useEffect, useLayoutEffect, useRef, useState } from "react";
import { X, Leaf, Minus, Plus, Heart, Bell, BellOff } from "lucide-react";
import { fetchProductDetail } from "../../api/catalog";
import { apiFetch } from "../../api/client";
import { subscribeRestock, unsubscribeRestock } from "../../api/replenishment";
import type { ProductDetailResponse } from "../../types/catalog";
import MorphIcon from "../ui/MorphIcon";
import AnimatedNumber from "../ui/AnimatedNumber";
import SkeletonFade from "../ui/SkeletonFade";
import ProductMedia from "./ProductMedia";

interface ProductDetailSheetProps {
  storeId: number;
  slugOrSku: string | null;
  originRect?: DOMRect | null;
  getCartQty: (sku: string) => number;
  onClose: () => void;
  onUpdateCart: (
    sku: string,
    quantity: number,
    productName?: string,
    batchId?: number,
  ) => void;
  onSelectSubstitute: (slugOrSku: string) => void;
}

/**
 * Shared-element FLIP expanding sheet: expands directly from the clicked ProductCard
 * bounding rect into the detail modal and contracts smoothly back on close.
 */
export default function ProductDetailSheet({
  storeId,
  slugOrSku,
  originRect,
  getCartQty,
  onClose,
  onUpdateCart,
  onSelectSubstitute,
}: ProductDetailSheetProps) {
  const sheetRef = useRef<HTMLDivElement | null>(null);
  const [closing, setClosing] = useState(false);
  const [detail, setDetail] = useState<ProductDetailResponse | null>(null);
  const [selectedSku, setSelectedSku] = useState<string | null>(null);
  const [selectedBatchId, setSelectedBatchId] = useState<number | undefined>(
    undefined,
  );
  const [loading, setLoading] = useState(Boolean(slugOrSku));
  const [savedSkus, setSavedSkus] = useState<string[]>([]);
  const [notifySubscribed, setNotifySubscribed] = useState(false);
  const [notifyBusy, setNotifyBusy] = useState(false);

  useLayoutEffect(() => {
    const el = sheetRef.current;
    if (!el || !originRect) return;
    const prefersReduced =
      typeof window !== "undefined" &&
      window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
    if (prefersReduced) return;

    const target = el.getBoundingClientRect();
    const dx = originRect.left + originRect.width / 2 - (target.left + target.width / 2);
    const dy = originRect.top + originRect.height / 2 - (target.top + target.height / 2);
    const sx = Math.max(0.25, originRect.width / Math.max(1, target.width));
    const sy = Math.max(0.25, originRect.height / Math.max(1, target.height));

    el.animate(
      [
        {
          transform: `translate3d(${dx}px, ${dy}px, 0) scale(${sx}, ${sy})`,
          opacity: 0.6,
        },
        {
          transform: "translate3d(0, 0, 0) scale(1, 1)",
          opacity: 1,
        },
      ],
      {
        duration: 320,
        easing: "cubic-bezier(0.22, 1, 0.36, 1)",
      },
    );
  }, [originRect, slugOrSku]);

  const handleClose = () => {
    if (closing) return;
    const el = sheetRef.current;
    const prefersReduced =
      typeof window !== "undefined" &&
      window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
    if (!el || !originRect || prefersReduced) {
      onClose();
      return;
    }
    setClosing(true);
    const target = el.getBoundingClientRect();
    const dx = originRect.left + originRect.width / 2 - (target.left + target.width / 2);
    const dy = originRect.top + originRect.height / 2 - (target.top + target.height / 2);
    const sx = Math.max(0.25, originRect.width / Math.max(1, target.width));
    const sy = Math.max(0.25, originRect.height / Math.max(1, target.height));

    const anim = el.animate(
      [
        { transform: "translate3d(0, 0, 0) scale(1, 1)", opacity: 1 },
        {
          transform: `translate3d(${dx}px, ${dy}px, 0) scale(${sx}, ${sy})`,
          opacity: 0,
        },
      ],
      { duration: 220, easing: "cubic-bezier(0.4, 0, 1, 1)", fill: "forwards" },
    );
    anim.onfinish = () => onClose();
  };

  useEffect(() => {
    let active = true;
    apiFetch<string[]>("/wishlist")
      .then((list) => {
        if (active && Array.isArray(list)) setSavedSkus(list);
      })
      .catch(() => {
        // unauthenticated or unavailable
      });
    return () => {
      active = false;
    };
  }, []);

  const toggleWishlist = async (sku: string) => {
    try {
      const res = await apiFetch<{ sku: string; saved: boolean }>(
        `/wishlist/${encodeURIComponent(sku)}`,
        { method: "POST" },
      );
      setSavedSkus((prev) =>
        res.saved
          ? prev.includes(sku)
            ? prev
            : [...prev, sku]
          : prev.filter((item) => item !== sku),
      );
    } catch {
      // ignore if user not signed in
    }
  };

  useEffect(() => {
    if (!slugOrSku) return;
    let cancelled = false;
    fetchProductDetail(storeId, slugOrSku)
      .then((res) => {
        if (cancelled) return;
        setDetail(res);
        const preferred = res.product.preferredVariantSku;
        const initialSku =
          preferred && res.product.variants?.some((v) => v.sku === preferred)
            ? preferred
            : res.product.sku;
        setSelectedSku(initialSku);
        setSelectedBatchId(
          initialSku === res.product.sku ? res.product.batches?.[0]?.batchId : undefined,
        );
        setNotifySubscribed(Boolean(res.product.notifySubscribed));
      })
      .catch(() => {
        if (!cancelled) setDetail(null);
      })
      .finally(() => {
        if (!cancelled) setLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [storeId, slugOrSku]);

  if (!slugOrSku) return null;

  const p = detail?.product;
  const activeVariant =
    p?.variants?.find((v) => v.sku === selectedSku) ?? null;
  const activeSku = activeVariant?.sku ?? p?.sku ?? "";
  const activeClearancePct = activeVariant
    ? activeVariant.clearanceDiscountPct ?? null
    : p?.clearanceDiscountPct ?? null;
  const activeClearancePrice = activeVariant
    ? activeVariant.clearancePrice ?? null
    : p?.clearancePrice ?? null;
  const activePrice = Number(
    activeClearancePrice ?? activeVariant?.sellingPrice ?? p?.sellingPrice ?? 0,
  );
  const activeMrp = Number(activeVariant?.mrp ?? p?.mrp ?? 0);
  const activeUnit = activeVariant?.unit ?? p?.unit ?? "";
  const activeUnitPrice = activeVariant?.unitPriceLabel ?? p?.unitPriceLabel;
  const activeStock = activeVariant?.availableStock ?? p?.availableStock ?? 0;
  const qty = activeSku ? getCartQty(activeSku) : 0;
  const isSaved = activeSku ? savedSkus.includes(activeSku) : false;

  const skeleton = (
    <div className="grid sm:grid-cols-2 gap-6 py-2">
      <div className="flyck-skeleton rounded-[12px] aspect-square w-full" />
      <div className="space-y-4">
        <div className="flyck-skeleton h-4 w-24 rounded-full" />
        <div className="flyck-skeleton h-8 w-5/6 rounded-[8px]" />
        <div className="flyck-skeleton h-12 w-full rounded-[8px]" />
        <div className="grid grid-cols-4 gap-2">
          {Array.from({ length: 4 }).map((_, i) => (
            <div key={i} className="flyck-skeleton h-12 rounded-[12px]" />
          ))}
        </div>
      </div>
    </div>
  );

  return (
    <div className="fixed inset-0 z-50 flex items-end md:items-center justify-center bg-black/45">
      <div
        className="absolute inset-0 animate-apple-fade"
        onClick={handleClose}
        aria-hidden="true"
      />
      <div
        ref={sheetRef}
        role="dialog"
        aria-modal="true"
        aria-label={p?.name ?? "Product details"}
        className="relative w-full md:max-w-2xl max-h-[90dvh] overflow-y-auto apple-sheet-glass border rounded-t-[24px] md:rounded-[24px] p-5 sm:p-6 space-y-5"
      >
        <div className="flex items-center justify-between">
          <span className="text-xs font-medium text-[var(--ink-secondary)]">
            {p ? `${p.category} • ${p.subCategory ?? "Essentials"}` : "Product details"}
          </span>
          <div className="flex items-center gap-2">
            {activeSku && (
              <button
                type="button"
                onClick={() => void toggleWishlist(activeSku)}
                aria-label={isSaved ? "Remove from wishlist" : "Save to wishlist"}
                className="btn-tactile w-9 h-9 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
              >
                <MorphIcon
                  active={isSaved}
                  size={16}
                  iconA={<Heart className="w-4 h-4" />}
                  iconB={<Heart className="w-4 h-4 fill-[var(--status-danger)] text-[var(--status-danger)]" />}
                />
              </button>
            )}
            <button
              type="button"
              onClick={handleClose}
              aria-label="Close product details"
              className="btn-tactile w-9 h-9 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
            >
              <X className="w-4 h-4" />
            </button>
          </div>
        </div>

        <SkeletonFade loading={loading || !p || !detail} skeleton={skeleton}>
          {p && detail ? (
            <div className="space-y-5">
              <div className="grid sm:grid-cols-2 gap-6">
                <ProductMedia
                  imageKey={p.imageKey}
                  imageUrl={p.imageUrl}
                  categorySlug={p.categorySlug}
                  alt={p.name}
                  size={400}
                  eager
                  outOfStock={activeStock <= 0}
                  className="rounded-[12px]"
                  imgClassName="p-6"
                  iconSizeClass="w-16 h-16"
                />

                <div className="space-y-4">
                  <div>
                    <div className="flex items-center gap-2">
                      {p.brand && (
                        <div className="text-xs font-medium text-[var(--ink-secondary)]">
                          {p.brand}
                        </div>
                      )}
                      {p.dietaryType &&
                        ["VEG", "VEGAN", "EGG", "NON_VEG"].includes(p.dietaryType.toUpperCase()) && (
                          <span className="text-[10px] font-semibold px-2 py-0.5 rounded-full bg-[var(--surface-3)] text-[var(--ink-secondary)]">
                            {p.dietaryType.replace("_", " ")}
                          </span>
                        )}
                      {activeClearancePct && (
                        <span className="text-[10px] font-bold px-2 py-0.5 rounded-full bg-[var(--accent)] text-[var(--accent-ink)] tabular-nums">
                          CLEARANCE {activeClearancePct}% OFF
                        </span>
                      )}
                    </div>
                    <h2 className="font-display text-2xl font-bold text-[var(--ink-primary)] mt-1">
                      {p.name}
                    </h2>
                    {p.shortHighlight && (
                      <div className="text-xs font-medium text-[var(--ink-secondary)] mt-1">
                        {p.shortHighlight}
                      </div>
                    )}
                    {detail.description && (
                      <p className="text-xs text-[var(--ink-secondary)] mt-2 leading-relaxed">
                        {detail.description}
                      </p>
                    )}
                  </div>

                  {p.variants && p.variants.length > 0 && (
                    <div className="space-y-2">
                      <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--ink-secondary)]">
                        Pack Size
                      </div>
                      <div className="flex flex-wrap gap-2">
                        {p.variants.map((v) => {
                          const selected = v.sku === activeSku;
                          return (
                            <button
                              key={v.sku}
                              type="button"
                              onClick={() => {
                                setSelectedSku(v.sku);
                                setSelectedBatchId(
                                  v.sku === p.sku ? p.batches?.[0]?.batchId : undefined,
                                );
                              }}
                              className={`btn-tactile px-3 py-1 rounded-full text-xs font-semibold border cursor-pointer tabular-nums ${
                                selected
                                  ? "bg-[var(--accent)] border-[var(--accent)] text-[var(--accent-ink)]"
                                  : "border-[var(--border-subtle)] bg-[var(--surface-1)] text-[var(--ink-primary)]"
                              }`}
                            >
                              {v.unit} • ₹{Number(v.clearancePrice ?? v.sellingPrice).toFixed(0)}
                              {v.clearanceDiscountPct ? ` • -${v.clearanceDiscountPct}%` : ""}
                            </button>
                          );
                        })}
                      </div>
                    </div>
                  )}

                  {p.batches && p.batches.length > 0 && (
                    <div className="space-y-2">
                      <div className="text-[11px] font-semibold uppercase tracking-wide text-[var(--ink-secondary)]">
                        Batch Freshness
                      </div>
                      <div className="flex flex-wrap gap-2">
                        {p.batches.map((b) => {
                          const active = selectedBatchId === b.batchId;
                          return (
                            <button
                              key={b.batchId}
                              type="button"
                              onClick={() => setSelectedBatchId(b.batchId)}
                              className={`btn-tactile inline-flex items-center gap-1 px-3 py-1 rounded-full text-xs font-medium border cursor-pointer ${
                                active
                                  ? "bg-[var(--accent-soft)] border-[var(--accent-border-safe)] text-[var(--ink-primary)] font-semibold"
                                  : "border-[var(--border-subtle)] bg-[var(--surface-1)] text-[var(--ink-secondary)]"
                              }`}
                            >
                              <Leaf className="w-3 h-3" />
                              {b.freshnessTag} ({b.availableQuantity})
                              {b.clearanceDiscountPct ? ` • -${b.clearanceDiscountPct}%` : ""}
                            </button>
                          );
                        })}
                      </div>
                    </div>
                  )}

                  {/* Hairline-divided details table: omits EVERY null/unverified row */}
                  {(() => {
                    const hasVerifiedNutrition = Boolean(detail.nutritionInfo);
                    const detailRows: Array<{ label: string; value: string }> = [];
                    if (detail.ingredients?.trim()) {
                      detailRows.push({ label: "Ingredients", value: detail.ingredients.trim() });
                    }
                    if (hasVerifiedNutrition && detail.nutritionInfo) {
                      detailRows.push({ label: "Nutrition", value: detail.nutritionInfo });
                    }
                    if (p.allergens?.trim()) {
                      detailRows.push({ label: "Allergens", value: p.allergens.trim() });
                    }
                    if (detail.shelfLife?.trim()) {
                      detailRows.push({ label: "Shelf life", value: detail.shelfLife.trim() });
                    }
                    if (detail.storageInfo?.trim()) {
                      detailRows.push({ label: "Storage", value: detail.storageInfo.trim() });
                    }
                    if (detail.countryOfOrigin?.trim()) {
                      detailRows.push({ label: "Country of origin", value: detail.countryOfOrigin.trim() });
                    }
                    detailRows.push({
                      label: "Category",
                      value: p.subCategory ? `${p.category} • ${p.subCategory}` : p.category,
                    });
                    if (p.imageAttribution?.trim() && p.imageLicense?.trim()) {
                      detailRows.push({
                        label: "Image source",
                        value: `${p.imageLicense} — ${p.imageAttribution}`,
                      });
                    }
                    return (
                      <dl className="divide-y apple-hairline border-y apple-hairline text-[11px]">
                        {detailRows.map((row) => (
                          <div key={row.label} className="py-2 flex items-start justify-between gap-4">
                            <dt className="text-[var(--ink-muted)] shrink-0">{row.label}</dt>
                            <dd className="text-[var(--ink-primary)] text-right break-words">
                              {row.value}
                            </dd>
                          </div>
                        ))}
                      </dl>
                    );
                  })()}
                </div>
              </div>

              {detail.substitutes.length > 0 && (
                <div className="space-y-2 pt-3 border-t apple-hairline">
                  <div className="text-xs font-semibold text-[var(--ink-primary)]">
                    Similar in {p.subCategory ?? p.category}
                  </div>
                  <div className="flex gap-2 overflow-x-auto apple-snap-x pb-1">
                    {detail.substitutes.map((sub) => (
                      <button
                        key={sub.sku}
                        type="button"
                        onClick={() => onSelectSubstitute(sub.slug || sub.sku)}
                        className="btn-tactile apple-snap-item shrink-0 w-36 p-3 rounded-[12px] apple-card text-left cursor-pointer hover:bg-[var(--surface-2)]"
                      >
                        <div className="text-[11px] font-semibold text-[var(--ink-primary)] truncate">
                          {sub.name}
                        </div>
                        <div className="text-[11px] text-[var(--ink-secondary)] tabular-nums mt-1">
                          {sub.unit} • ₹{Number(sub.sellingPrice).toFixed(0)}
                        </div>
                      </button>
                    ))}
                  </div>
                </div>
              )}

              <div className="sticky bottom-0 pt-3 border-t apple-hairline flex items-center justify-between gap-4">
                <div className="tabular-nums">
                  <div className="text-lg font-bold text-[var(--ink-primary)]">
                    <AnimatedNumber
                      value={activePrice}
                      decimals={Number.isInteger(activePrice) ? 0 : 2}
                      prefix="₹"
                    />
                    {activeMrp > activePrice && (
                      <span className="ml-2 text-xs text-[var(--ink-muted)] line-through font-normal">
                        ₹{activeMrp.toFixed(0)}
                      </span>
                    )}
                  </div>
                  <div className="text-[11px] text-[var(--ink-secondary)]">
                    {activeUnit} {activeUnitPrice ? `(${activeUnitPrice})` : ""} • Incl.{" "}
                    {Number(detail.gstRate).toFixed(0)}% GST
                  </div>
                </div>

                {activeStock <= 0 ? (
                  <div className="flex items-center gap-2">
                    {p.restockStatus && (
                      <span className="text-[11px] font-medium text-[var(--ink-secondary)] tabular-nums">
                        Restocking
                      </span>
                    )}
                    <button
                      type="button"
                      disabled={notifyBusy}
                      onClick={async () => {
                        setNotifyBusy(true);
                        try {
                          if (notifySubscribed) {
                            await unsubscribeRestock(storeId, activeSku);
                            setNotifySubscribed(false);
                          } else {
                            await subscribeRestock(storeId, activeSku);
                            setNotifySubscribed(true);
                          }
                        } catch {
                          // ignore if unauthenticated
                        } finally {
                          setNotifyBusy(false);
                        }
                      }}
                      className={`btn-tactile h-11 px-4 rounded-full text-xs font-bold inline-flex items-center gap-1.5 cursor-pointer disabled:opacity-50 ${
                        notifySubscribed
                          ? "bg-[var(--accent)] text-[var(--accent-ink)]"
                          : "border border-[var(--border-strong)] bg-[var(--surface-2)] text-[var(--ink-primary)]"
                      }`}
                    >
                      {notifySubscribed ? <BellOff className="w-3.5 h-3.5" /> : <Bell className="w-3.5 h-3.5" />}
                      {notifySubscribed ? "Restock alert on" : "Notify me"}
                    </button>
                  </div>
                ) : qty === 0 ? (
                  <button
                    type="button"
                    onClick={() =>
                      onUpdateCart(
                        activeSku,
                        1,
                        p.name,
                        activeSku === p.sku ? selectedBatchId : undefined,
                      )
                    }
                    className="h-11 px-6 rounded-full apple-btn-primary text-sm font-bold cursor-pointer"
                  >
                    Add to Basket
                  </button>
                ) : (
                  <div className="h-11 inline-flex items-center gap-3 px-2 rounded-full apple-btn-primary">
                    <button
                      type="button"
                      onClick={() => onUpdateCart(activeSku, qty - 1)}
                      className="btn-tactile w-8 h-8 flex items-center justify-center rounded-full hover:bg-black/10 cursor-pointer"
                    >
                      <Minus className="w-4 h-4" />
                    </button>
                    <AnimatedNumber value={qty} durationMs={180} className="text-sm font-bold min-w-[18px] text-center" />
                    <button
                      type="button"
                      disabled={qty >= activeStock}
                      onClick={() => onUpdateCart(activeSku, qty + 1)}
                      className="btn-tactile w-8 h-8 flex items-center justify-center rounded-full hover:bg-black/10 cursor-pointer disabled:opacity-40"
                    >
                      <Plus className="w-4 h-4" />
                    </button>
                  </div>
                )}
              </div>
            </div>
          ) : (
            <div className="py-12 text-center text-sm text-[var(--ink-secondary)]">
              Unable to load product details.
            </div>
          )}
        </SkeletonFade>
      </div>
    </div>
  );
}

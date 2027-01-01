import { useEffect, useRef, useState } from "react";
import { AnimatePresence, motion } from "motion/react";
import { X, Minus, Plus, Check, Heart, Bell, BellOff } from "lucide-react";
import { fetchProductDetail } from "../../api/catalog";
import { apiFetch } from "../../api/client";
import { subscribeRestock, unsubscribeRestock } from "../../api/replenishment";
import type { ProductDetailResponse } from "../../types/catalog";
import { formatINR } from "../../lib/format";
import { CountUp, GenieDialog, Pressable, TextMorph, dur, spring } from "../../motion";
import MorphIcon from "../ui/MorphIcon";
import SkeletonFade from "../ui/SkeletonFade";
import ProductMedia from "./ProductMedia";

const ADDED_CONFIRMATION_MS = 600;

interface ProductDetailSheetProps {
  storeId: number;
  slugOrSku: string | null;
  /** Kept for API compatibility; the dialog now opens with its own spring. */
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

function availabilityCopy(stock: number, restocking: boolean): { text: string; tone: "ok" | "low" | "out" } {
  if (stock <= 0) {
    return { text: restocking ? "Out of stock right now, restocking soon" : "Out of stock right now", tone: "out" };
  }
  if (stock <= 4) return { text: `Only ${stock} left`, tone: "low" };
  return { text: "In stock at your store", tone: "ok" };
}

/**
 * Bottom sheet on phones, centred dialog on larger screens.
 * Concentric radii: panel 28px = media and groups 16px + 12px padding.
 */
export default function ProductDetailSheet({
  storeId,
  slugOrSku,
  getCartQty,
  onClose,
  onUpdateCart,
  onSelectSubstitute,
}: ProductDetailSheetProps) {
  const [open, setOpen] = useState(Boolean(slugOrSku));
  const closeTimer = useRef<number | undefined>(undefined);
  const addedTimer = useRef<number | undefined>(undefined);
  const [detail, setDetail] = useState<ProductDetailResponse | null>(null);
  const [selectedSku, setSelectedSku] = useState<string | null>(null);
  const [selectedBatchId, setSelectedBatchId] = useState<number | undefined>(undefined);
  const [loading, setLoading] = useState(Boolean(slugOrSku));
  const [savedSkus, setSavedSkus] = useState<string[]>([]);
  const [notifySubscribed, setNotifySubscribed] = useState(false);
  const [notifyBusy, setNotifyBusy] = useState(false);
  const [justAdded, setJustAdded] = useState(false);

  useEffect(
    () => () => {
      window.clearTimeout(closeTimer.current);
      window.clearTimeout(addedTimer.current);
    },
    [],
  );

  const handleClose = () => {
    if (!open) return;
    setOpen(false);
    window.clearTimeout(closeTimer.current);
    closeTimer.current = window.setTimeout(onClose, dur.panel * 1000);
  };

  useEffect(() => {
    let active = true;
    apiFetch<string[]>("/wishlist")
      .then((list) => {
        if (active && Array.isArray(list)) setSavedSkus(list);
      })
      .catch(() => {
        // signed out or unavailable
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
        setSelectedBatchId(initialSku === res.product.sku ? res.product.batches?.[0]?.batchId : undefined);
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
  const activeVariant = p?.variants?.find((v) => v.sku === selectedSku) ?? null;
  const activeSku = activeVariant?.sku ?? p?.sku ?? "";
  const activeClearancePct = activeVariant
    ? (activeVariant.clearanceDiscountPct ?? null)
    : (p?.clearanceDiscountPct ?? null);
  const activeClearancePrice = activeVariant
    ? (activeVariant.clearancePrice ?? null)
    : (p?.clearancePrice ?? null);
  const activePrice = Number(activeClearancePrice ?? activeVariant?.sellingPrice ?? p?.sellingPrice ?? 0);
  const activeMrp = Number(activeVariant?.mrp ?? p?.mrp ?? 0);
  const activeUnit = activeVariant?.unit ?? p?.unit ?? "";
  const activeUnitPrice = activeVariant?.unitPriceLabel ?? p?.unitPriceLabel;
  const activeStock = activeVariant?.availableStock ?? p?.availableStock ?? 0;
  const qty = activeSku ? getCartQty(activeSku) : 0;
  const isSaved = activeSku ? savedSkus.includes(activeSku) : false;
  const availability = availabilityCopy(activeStock, Boolean(p?.restockStatus));
  const showAddButton = qty === 0 || justAdded;

  const handleAdd = () => {
    if (!p || justAdded) return;
    onUpdateCart(activeSku, 1, p.name, activeSku === p.sku ? selectedBatchId : undefined);
    setJustAdded(true);
    window.clearTimeout(addedTimer.current);
    addedTimer.current = window.setTimeout(() => setJustAdded(false), ADDED_CONFIRMATION_MS);
  };

  const handleNotify = async () => {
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
  };

  const skeleton = (
    <div className="grid gap-4 sm:grid-cols-2">
      <div className="flyck-skeleton aspect-square w-full rounded-[16px]" />
      <div className="space-y-4 py-2">
        <div className="flyck-skeleton h-4 w-24 rounded-full" />
        <div className="flyck-skeleton h-8 w-5/6 rounded-[8px]" />
        <div className="flyck-skeleton h-14 w-full rounded-[12px]" />
        <div className="flex gap-2">
          {Array.from({ length: 3 }).map((_, i) => (
            <div key={i} className="flyck-skeleton h-11 w-20 rounded-full" />
          ))}
        </div>
      </div>
    </div>
  );

  const detailRows: Array<{ label: string; value: string }> = [];
  if (detail && p) {
    if (detail.ingredients?.trim()) detailRows.push({ label: "Ingredients", value: detail.ingredients.trim() });
    if (detail.nutritionInfo) detailRows.push({ label: "Nutrition", value: detail.nutritionInfo });
    if (p.allergens?.trim()) detailRows.push({ label: "Allergens", value: p.allergens.trim() });
    if (detail.shelfLife?.trim()) detailRows.push({ label: "Shelf life", value: detail.shelfLife.trim() });
    if (detail.storageInfo?.trim()) detailRows.push({ label: "Storage", value: detail.storageInfo.trim() });
    if (detail.countryOfOrigin?.trim()) detailRows.push({ label: "Made in", value: detail.countryOfOrigin.trim() });
    if (p.imageAttribution?.trim() && p.imageLicense?.trim()) {
      detailRows.push({ label: "Photo", value: `${p.imageLicense}, ${p.imageAttribution}` });
    }
  }

  return (
    <GenieDialog
      open={open}
      onClose={handleClose}
      label={p?.name ?? "Product details"}
      className="fixed inset-x-0 bottom-0 flex max-h-[90dvh] flex-col overflow-hidden rounded-t-[28px] bg-[var(--surface-2)] md:static md:w-[44rem] md:max-w-[calc(100vw-2rem)] md:rounded-[28px]"
    >
      <div className="flex shrink-0 items-center justify-between gap-2 px-4 pt-3">
        <span className="min-w-0 truncate text-[13px] font-medium text-[var(--ink-secondary)]">
          {p ? `${p.category}${p.subCategory ? ` / ${p.subCategory}` : ""}` : "Product details"}
        </span>
        <div className="flex shrink-0 items-center gap-1.5">
          {activeSku && (
            <Pressable
              onClick={() => void toggleWishlist(activeSku)}
              aria-label={isSaved ? "Remove from saved items" : "Save for later"}
              aria-pressed={isSaved}
              className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)]"
            >
              <MorphIcon
                active={isSaved}
                size={18}
                iconA={<Heart className="h-[18px] w-[18px]" />}
                iconB={<Heart className="h-[18px] w-[18px] fill-[var(--status-danger)] text-[var(--status-danger)]" />}
              />
            </Pressable>
          )}
          <Pressable
            onClick={handleClose}
            aria-label="Close product details"
            className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)]"
          >
            <X className="h-4 w-4" />
          </Pressable>
        </div>
      </div>

      <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain px-3 pb-3 pt-2">
        <SkeletonFade loading={loading || !p || !detail} skeleton={skeleton}>
          {p && detail ? (
            <div className="space-y-4">
              <div className="grid gap-4 sm:grid-cols-2">
                <div className="relative">
                  {activeClearancePct ? (
                    <span className="num-slashed absolute left-3 top-3 z-10 rounded-full bg-[var(--accent)] px-2.5 py-1 text-xs font-bold text-[var(--accent-ink)]">
                      {activeClearancePct}% off
                    </span>
                  ) : null}
                  <ProductMedia
                    imageKey={p.imageKey}
                    imageUrl={p.imageUrl}
                    categorySlug={p.categorySlug}
                    subCategorySlug={p.subCategorySlug}
                    alt={p.name}
                    size={480}
                    eager
                    outOfStock={activeStock <= 0}
                    className="rounded-[16px]"
                    imgClassName="p-6"
                    iconSizeClass="w-20 h-20"
                  />
                </div>

                <div className="min-w-0 space-y-4 px-1 sm:py-2">
                  <div>
                    {p.brand && <p className="text-[13px] font-medium text-[var(--ink-secondary)]">{p.brand}</p>}
                    <h2 className="font-display mt-0.5 text-balance text-2xl font-bold leading-tight text-[var(--ink-primary)]">
                      {p.name}
                    </h2>
                    {p.shortHighlight && (
                      <p className="mt-1.5 text-sm text-[var(--ink-secondary)]">{p.shortHighlight}</p>
                    )}
                    <p
                      className={`mt-2 inline-flex items-center gap-1.5 text-[13px] font-medium ${
                        availability.tone === "ok"
                          ? "text-[var(--brand-ink)]"
                          : availability.tone === "low"
                            ? "text-[var(--ink-primary)]"
                            : "text-[var(--ink-secondary)]"
                      }`}
                    >
                      <span
                        aria-hidden="true"
                        className={`h-1.5 w-1.5 rounded-full ${
                          availability.tone === "ok"
                            ? "bg-[var(--status-success)]"
                            : availability.tone === "low"
                              ? "bg-[var(--status-warn)]"
                              : "bg-[var(--ink-muted)]"
                        }`}
                      />
                      {availability.text}
                    </p>
                  </div>

                  {p.variants && p.variants.length > 1 && (
                    <div role="radiogroup" aria-label="Pack size" className="flex flex-wrap gap-2">
                      {p.variants.map((v) => {
                        const selected = v.sku === activeSku;
                        const vPrice = Number(v.clearancePrice ?? v.sellingPrice);
                        return (
                          <button
                            key={v.sku}
                            type="button"
                            role="radio"
                            aria-checked={selected}
                            onClick={() => {
                              setSelectedSku(v.sku);
                              setSelectedBatchId(v.sku === p.sku ? p.batches?.[0]?.batchId : undefined);
                            }}
                            className={`relative flex min-h-[44px] cursor-pointer flex-col items-start justify-center whitespace-nowrap rounded-[14px] px-3.5 py-1.5 text-left transition-colors ${
                              selected
                                ? "bg-[var(--brand)] text-[var(--ink-inverse)]"
                                : "bg-[var(--surface-3)] text-[var(--ink-primary)] hover:bg-[var(--brand-soft)]"
                            }`}
                          >
                            <span className="text-[13px] font-semibold">{v.unit}</span>
                            <span className="num-slashed text-[11px] opacity-80">{formatINR(vPrice, 0)}</span>
                          </button>
                        );
                      })}
                    </div>
                  )}

                  {p.batches && p.batches.length > 1 && (
                    <div className="space-y-1.5">
                      <p className="text-[13px] font-medium text-[var(--ink-secondary)]">Freshness</p>
                      <div className="flex flex-wrap gap-2">
                        {p.batches.map((b) => {
                          const on = selectedBatchId === b.batchId;
                          return (
                            <button
                              key={b.batchId}
                              type="button"
                              aria-pressed={on}
                              onClick={() => setSelectedBatchId(b.batchId)}
                              className={`inline-flex h-11 cursor-pointer items-center whitespace-nowrap rounded-full px-4 text-[13px] font-medium transition-colors ${
                                on
                                  ? "bg-[var(--brand-soft)] text-[var(--brand-ink)]"
                                  : "bg-[var(--surface-3)] text-[var(--ink-secondary)]"
                              }`}
                            >
                              {b.freshnessTag}
                              {b.clearanceDiscountPct ? ` · ${b.clearanceDiscountPct}% off` : ""}
                            </button>
                          );
                        })}
                      </div>
                    </div>
                  )}

                  {detail.description && (
                    <p className="text-sm leading-relaxed text-[var(--ink-secondary)]">{detail.description}</p>
                  )}
                </div>
              </div>

              {detailRows.length > 0 && (
                <dl className="divide-y divide-[var(--border-subtle)] rounded-[16px] bg-[var(--surface-3)] px-4 text-[13px]">
                  {detailRows.map((row) => (
                    <div key={row.label} className="flex items-start justify-between gap-6 py-2.5">
                      <dt className="shrink-0 text-[var(--ink-secondary)]">{row.label}</dt>
                      <dd className="break-words text-right text-[var(--ink-primary)]">{row.value}</dd>
                    </div>
                  ))}
                </dl>
              )}

              {detail.substitutes.length > 0 && (
                <section className="space-y-2" aria-label="Similar products">
                  <h3 className="px-1 text-sm font-semibold text-[var(--ink-primary)]">
                    More in {p.subCategory ?? p.category}
                  </h3>
                  <div className="apple-snap-x -mx-3 flex gap-2.5 overflow-x-auto px-3 pb-1">
                    {detail.substitutes.map((sub) => (
                      <button
                        key={sub.sku}
                        type="button"
                        onClick={() => onSelectSubstitute(sub.slug || sub.sku)}
                        className="apple-snap-item w-36 shrink-0 cursor-pointer rounded-[16px] bg-[var(--surface-3)] p-2 text-left transition-colors hover:bg-[var(--brand-soft)]"
                      >
                        <ProductMedia
                          imageKey={sub.imageKey}
                          imageUrl={sub.imageUrl}
                          categorySlug={sub.categorySlug}
                          subCategorySlug={sub.subCategorySlug}
                          alt={sub.name}
                          size={160}
                          className="rounded-[8px]"
                          imgClassName="p-2"
                          iconSizeClass="w-8 h-8"
                        />
                        <span className="mt-2 block truncate px-1 text-xs font-semibold text-[var(--ink-primary)]">
                          {sub.name}
                        </span>
                        <span className="num-slashed block px-1 text-xs text-[var(--ink-secondary)]">
                          {sub.unit} · {formatINR(Number(sub.sellingPrice), 0)}
                        </span>
                      </button>
                    ))}
                  </div>
                </section>
              )}
            </div>
          ) : (
            <p className="py-12 text-center text-sm text-[var(--ink-secondary)]">
              We couldn&apos;t load this product. Close and try again.
            </p>
          )}
        </SkeletonFade>
      </div>

      {p && detail && (
        <div className="flex shrink-0 items-center justify-between gap-3 bg-[var(--surface-1)] px-4 pb-[max(0.75rem,env(safe-area-inset-bottom))] pt-3">
          <div className="min-w-0 leading-tight">
            <div className="flex items-baseline gap-2">
              <CountUp value={activePrice} kind="inr" className="num-slashed text-xl font-bold text-[var(--ink-primary)]" />
              {activeMrp > activePrice && (
                <span className="num-slashed text-xs text-[var(--ink-muted)] line-through">
                  {formatINR(activeMrp, 0)}
                </span>
              )}
            </div>
            <p className="num-slashed mt-0.5 truncate text-xs text-[var(--ink-secondary)]">
              {activeUnit}
              {activeUnitPrice ? ` (${activeUnitPrice})` : ""} · incl. {Number(detail.gstRate).toFixed(0)}% GST
            </p>
          </div>

          {activeStock <= 0 ? (
            <Pressable
              disabled={notifyBusy}
              onClick={() => void handleNotify()}
              className={`inline-flex h-12 shrink-0 cursor-pointer items-center gap-2 whitespace-nowrap rounded-full px-5 text-sm font-bold disabled:opacity-50 ${
                notifySubscribed
                  ? "bg-[var(--brand-soft)] text-[var(--brand-ink)]"
                  : "bg-[var(--surface-3)] text-[var(--ink-primary)]"
              }`}
            >
              {notifySubscribed ? <BellOff className="h-4 w-4" /> : <Bell className="h-4 w-4" />}
              {notifySubscribed ? "Alert on" : "Tell me when it's back"}
            </Pressable>
          ) : (
            <motion.div
              layout
              transition={spring.snap}
              className="apple-btn-primary h-12 shrink-0 overflow-hidden rounded-full"
            >
              <AnimatePresence mode="popLayout" initial={false}>
                {showAddButton ? (
                  <motion.div
                    key="add"
                    layout="position"
                    initial={{ opacity: 0, scale: 0.94 }}
                    animate={{ opacity: 1, scale: 1 }}
                    exit={{ opacity: 0, scale: 0.94 }}
                    transition={spring.snap}
                  >
                    <Pressable
                      onClick={handleAdd}
                      className="inline-flex h-12 cursor-pointer items-center gap-2 whitespace-nowrap px-6 text-sm font-bold"
                    >
                      <MorphIcon
                        active={justAdded}
                        size={16}
                        iconA={<Plus className="h-4 w-4" strokeWidth={2.5} />}
                        iconB={<Check className="h-4 w-4" strokeWidth={2.5} />}
                      />
                      <TextMorph text={justAdded ? "Added" : "Add to bag"} />
                    </Pressable>
                  </motion.div>
                ) : (
                  <motion.div
                    key="stepper"
                    layout="position"
                    initial={{ opacity: 0, scale: 0.94 }}
                    animate={{ opacity: 1, scale: 1 }}
                    exit={{ opacity: 0, scale: 0.94 }}
                    transition={spring.snap}
                    className="inline-flex h-12 items-center px-1"
                  >
                    <Pressable
                      onClick={() => onUpdateCart(activeSku, qty - 1)}
                      aria-label="Decrease quantity"
                      className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full"
                    >
                      <Minus className="h-4 w-4" strokeWidth={2.5} />
                    </Pressable>
                    <CountUp value={qty} className="num-slashed min-w-[24px] text-center text-sm font-bold" />
                    <Pressable
                      disabled={qty >= activeStock}
                      onClick={() => onUpdateCart(activeSku, qty + 1)}
                      aria-label="Increase quantity"
                      className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full disabled:opacity-40"
                    >
                      <Plus className="h-4 w-4" strokeWidth={2.5} />
                    </Pressable>
                  </motion.div>
                )}
              </AnimatePresence>
            </motion.div>
          )}
        </div>
      )}
    </GenieDialog>
  );
}

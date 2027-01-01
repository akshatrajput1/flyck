import { useEffect, useRef, useState, type MouseEvent } from "react";
import { AnimatePresence, motion } from "motion/react";
import { Minus, Plus, Check, ChevronDown, Bell, BellOff } from "lucide-react";
import type { CatalogProductCard, VariantOption } from "../../types/catalog";
import { subscribeRestock, unsubscribeRestock } from "../../api/replenishment";
import { formatINR } from "../../lib/format";
import { CountUp, Pressable, TextMorph, spring } from "../../motion";
import MorphIcon from "../ui/MorphIcon";
import ProductMedia from "./ProductMedia";

const ADDED_CONFIRMATION_MS = 600;

function formatRestockEta(iso?: string | null): string | null {
  if (!iso) return null;
  const diffMin = Math.max(1, Math.round((new Date(iso).getTime() - Date.now()) / 60000));
  if (Number.isNaN(diffMin)) return null;
  return diffMin < 60 ? `~${diffMin} min` : `~${Math.round(diffMin / 60)} hr`;
}

interface ProductCardProps {
  product: CatalogProductCard;
  getCartQty: (sku: string) => number;
  onUpdateCart: (
    sku: string,
    quantity: number,
    productName?: string,
    batchId?: number,
  ) => void;
  onOpenDetail: (slugOrSku: string, originRect?: DOMRect | null) => void;
  compact?: boolean;
  eager?: boolean;
}

function DietaryDot({ type }: { type?: string | null }) {
  const t = (type || "").toUpperCase();
  if (t !== "VEG" && t !== "VEGAN" && t !== "EGG" && t !== "NON_VEG") {
    return null;
  }
  const color =
    t === "NON_VEG" ? "#C0392B" : t === "EGG" ? "#B7791F" : "#1F7A4D";
  const label = t === "NON_VEG" ? "Non-veg" : t === "EGG" ? "Contains egg" : "Vegetarian";
  return (
    <span
      title={label}
      aria-label={label}
      className="w-4 h-4 rounded-[4px] bg-[var(--surface-1)] border flex items-center justify-center shrink-0"
      style={{ borderColor: color }}
    >
      <span className="w-2 h-2 rounded-full" style={{ backgroundColor: color }} />
    </span>
  );
}

/**
 * Concentric radius geometry: outer card = 20px, padding = 12px -> inner well = 8px.
 * The card is a flex column and the footer sits at `mt-auto`, so price and Add line up
 * across every card in a row whether it has one pack size or several.
 * Golden yellow is only used for the discount tag.
 */
export default function ProductCard({
  product,
  getCartQty,
  onUpdateCart,
  onOpenDetail,
  compact = false,
  eager = false,
}: ProductCardProps) {
  const [selectedVariantSku, setSelectedVariantSku] = useState<string>(() => {
    const preferred = product.preferredVariantSku;
    if (preferred && product.variants?.some((v) => v.sku === preferred)) {
      return preferred;
    }
    return product.sku;
  });
  const [notifySubscribed, setNotifySubscribed] = useState<boolean>(
    Boolean(product.notifySubscribed),
  );
  const [notifyBusy, setNotifyBusy] = useState(false);
  const [justAdded, setJustAdded] = useState(false);
  const addedTimer = useRef<number | undefined>(undefined);

  useEffect(() => () => window.clearTimeout(addedTimer.current), []);

  const activeVariant: VariantOption | null =
    product.variants?.find((v) => v.sku === selectedVariantSku) ?? null;

  const activeSku = activeVariant?.sku ?? product.sku;
  const activeUnit =
    activeVariant?.unit ?? product.packSizeDisplay ?? product.unit;
  const activeMrp = Number(activeVariant?.mrp ?? product.mrp);
  const basePrice = Number(
    activeVariant?.sellingPrice ?? product.sellingPrice,
  );
  const activeClearancePct = activeVariant
    ? activeVariant.clearanceDiscountPct ?? null
    : product.clearanceDiscountPct ?? null;
  const activeClearancePrice = activeVariant
    ? activeVariant.clearancePrice ?? null
    : product.clearancePrice ?? null;
  const activePrice = Number(activeClearancePrice ?? basePrice);
  const activeDiscount = activeClearancePct ??
    activeVariant?.discountPercent ?? product.discountPercent;
  const activeStock = activeVariant?.availableStock ?? product.availableStock;
  const inStock = activeStock > 0;
  const qty = getCartQty(activeSku);
  const isRestocking = !inStock && Boolean(product.restockStatus);
  const restockEtaLabel = formatRestockEta(product.expectedRestockEta);
  const hasManyVariants = Boolean(product.variants && product.variants.length > 1);
  const lowStockLabel = inStock && activeStock <= 4 ? `Only ${activeStock} left` : null;

  const handleToggleNotify = async () => {
    if (notifyBusy) return;
    setNotifyBusy(true);
    try {
      if (notifySubscribed) {
        await unsubscribeRestock(product.storeId, activeSku);
        setNotifySubscribed(false);
      } else {
        await subscribeRestock(product.storeId, activeSku);
        setNotifySubscribed(true);
      }
    } catch {
      // unauthenticated or network error — fail silently on card toggle
    } finally {
      setNotifyBusy(false);
    }
  };

  const handleAdd = () => {
    if (justAdded) return;
    onUpdateCart(
      activeSku,
      1,
      product.name,
      activeSku === product.sku ? product.batches?.[0]?.batchId : undefined,
    );
    setJustAdded(true);
    window.clearTimeout(addedTimer.current);
    addedTimer.current = window.setTimeout(() => setJustAdded(false), ADDED_CONFIRMATION_MS);
  };

  const quietBadge = product.sponsored
    ? product.sponsorTag || "Sponsored"
    : activeClearancePct
      ? `Clearance ${activeClearancePct}% off`
      : activeDiscount > 0
        ? `${activeDiscount}% off`
        : null;

  const handleOpen = (event: MouseEvent<HTMLElement>) => {
    const rect = event.currentTarget.closest("[data-flip-key]")?.getBoundingClientRect() ?? null;
    onOpenDetail(activeVariant?.slug ?? product.slug ?? activeSku, rect);
  };

  const showAddButton = qty === 0 || justAdded;

  return (
    <div
      role="article"
      aria-label={product.name}
      data-flip-key={product.sku}
      className={`apple-card rounded-[20px] p-3 flex flex-col transition-colors hover:bg-[var(--surface-2)] ${
        compact ? "w-[164px] sm:w-[184px] shrink-0 snap-start" : ""
      }`}
    >
      {/* Concentric inner image well (20px outer - 12px pad = 8px inner) */}
      <div
        onClick={handleOpen}
        className="relative rounded-[8px] overflow-hidden cursor-pointer"
      >
        {quietBadge && (
          <span
            className={`absolute top-2 left-2 z-10 px-2 py-0.5 rounded-full text-[10px] font-bold tracking-tight tabular-nums ${
              product.sponsored
                ? "bg-[var(--surface-1)]/90 text-[var(--ink-secondary)] border border-[var(--border-subtle)]"
                : "bg-[var(--accent)] text-[var(--accent-ink)]"
            }`}
          >
            {quietBadge}
          </span>
        )}

        <div className="absolute top-2 right-2 z-10">
          <DietaryDot type={product.dietaryType} />
        </div>

        <ProductMedia
          imageKey={product.imageKey}
          imageUrl={product.imageUrl}
          categorySlug={product.categorySlug}
          subCategorySlug={product.subCategorySlug}
          alt={product.name}
          size={400}
          eager={eager}
          outOfStock={!inStock}
          className="rounded-[8px]"
          imgClassName="p-2"
        />

        {!inStock && (
          <div className="absolute inset-x-0 bottom-0 z-10 bg-[var(--surface-0)]/85 py-1 px-1.5 text-center text-[10px] font-semibold text-[var(--ink-secondary)] truncate tabular-nums">
            {isRestocking
              ? restockEtaLabel
                ? `Restocking · ${restockEtaLabel}`
                : "Restocking soon"
              : "Out of stock"}
          </div>
        )}
      </div>

      {/* Metadata: brand once, name, then the pack size inside one pill */}
      <div className="mt-3 flex flex-col flex-1 gap-1">
        <div className="h-4 text-[11px] font-medium text-[var(--ink-secondary)] truncate">
          {product.brand ?? ""}
        </div>

        <h3
          onClick={handleOpen}
          className="text-[13px] font-semibold leading-snug text-[var(--ink-primary)] line-clamp-2 min-h-[2.25rem] cursor-pointer hover:opacity-80"
        >
          {product.name}
        </h3>

        <div className="h-7 flex items-center gap-2 min-w-0">
          {hasManyVariants ? (
            <div className="relative inline-block max-w-full">
              <select
                aria-label={`Select pack size for ${product.name}`}
                value={activeSku}
                onChange={(e) => setSelectedVariantSku(e.target.value)}
                className="appearance-none h-7 pr-6 pl-2.5 rounded-full text-[11px] font-medium bg-[var(--surface-3)] text-[var(--ink-primary)] cursor-pointer focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--focus-ring)] tabular-nums"
              >
                {product.variants?.map((v) => (
                  <option key={v.sku} value={v.sku}>
                    {v.unit}
                  </option>
                ))}
              </select>
              <ChevronDown className="w-3 h-3 text-[var(--ink-muted)] pointer-events-none absolute right-2 top-1/2 -translate-y-1/2" />
            </div>
          ) : (
            <span className="inline-flex items-center h-7 px-2.5 rounded-full text-[11px] font-medium bg-[var(--surface-3)] text-[var(--ink-primary)] tabular-nums truncate max-w-full">
              {activeUnit}
            </span>
          )}
          {lowStockLabel && (
            <span className="text-[11px] text-[var(--ink-muted)] truncate tabular-nums">{lowStockLabel}</span>
          )}
        </div>

        {/* Footer pinned to the bottom of the card */}
        <div className="mt-auto pt-2 flex items-center justify-between gap-2">
          <div className="num-slashed leading-tight min-w-0">
            <CountUp
              value={activePrice}
              kind="inr"
              className="block text-[14px] font-bold text-[var(--ink-primary)]"
            />
            <span className="block h-4 text-[11px] text-[var(--ink-muted)] line-through">
              {activeMrp > activePrice ? formatINR(activeMrp, 0) : ""}
            </span>
          </div>

          {!inStock ? (
            <Pressable
              disabled={notifyBusy}
              onClick={() => void handleToggleNotify()}
              aria-label={notifySubscribed ? "Cancel restock alert" : "Notify me when back in stock"}
              className={`h-9 px-3 rounded-full text-[11px] font-semibold inline-flex items-center gap-1 whitespace-nowrap shrink-0 cursor-pointer disabled:opacity-50 ${
                notifySubscribed
                  ? "bg-[var(--brand-soft)] text-[var(--brand-ink)]"
                  : "border border-[var(--border-strong)] bg-[var(--surface-2)] text-[var(--ink-primary)]"
              }`}
            >
              {notifySubscribed ? <BellOff className="w-3 h-3" /> : <Bell className="w-3 h-3" />}
              {notifySubscribed ? "Alert on" : "Notify me"}
            </Pressable>
          ) : (
            <motion.div
              layout
              transition={spring.snap}
              className="h-9 shrink-0 rounded-full bg-[var(--brand-soft)] text-[var(--brand-ink)] overflow-hidden"
            >
              <AnimatePresence mode="popLayout" initial={false}>
                {showAddButton ? (
                  <motion.div
                    key="add"
                    layout="position"
                    initial={{ opacity: 0, scale: 0.92 }}
                    animate={{ opacity: 1, scale: 1 }}
                    exit={{ opacity: 0, scale: 0.92 }}
                    transition={spring.snap}
                    className="h-9"
                  >
                    <Pressable
                      onClick={handleAdd}
                      aria-label={`Add ${product.name} to basket`}
                      className="h-9 pl-3 pr-3.5 inline-flex items-center gap-1.5 text-xs font-bold whitespace-nowrap cursor-pointer"
                    >
                      <MorphIcon
                        active={justAdded}
                        size={14}
                        iconA={<Plus className="w-3.5 h-3.5" strokeWidth={2.5} />}
                        iconB={<Check className="w-3.5 h-3.5" strokeWidth={2.5} />}
                      />
                      <TextMorph text={justAdded ? "Added" : "Add"} />
                    </Pressable>
                  </motion.div>
                ) : (
                  <motion.div
                    key="stepper"
                    layout="position"
                    initial={{ opacity: 0, scale: 0.92 }}
                    animate={{ opacity: 1, scale: 1 }}
                    exit={{ opacity: 0, scale: 0.92 }}
                    transition={spring.snap}
                    className="h-9 inline-flex items-center px-1"
                  >
                    <Pressable
                      aria-label={`Decrease quantity of ${product.name}`}
                      onClick={() => onUpdateCart(activeSku, qty - 1)}
                      className="w-8 h-8 flex items-center justify-center rounded-full hover:bg-[var(--surface-3)] cursor-pointer"
                    >
                      <Minus className="w-3.5 h-3.5" strokeWidth={2.5} />
                    </Pressable>
                    <CountUp value={qty} className="min-w-[20px] text-center text-xs font-bold" />
                    <Pressable
                      disabled={qty >= activeStock}
                      aria-label={`Increase quantity of ${product.name}`}
                      onClick={() => onUpdateCart(activeSku, qty + 1)}
                      className="w-8 h-8 flex items-center justify-center rounded-full hover:bg-[var(--surface-3)] cursor-pointer disabled:opacity-40"
                    >
                      <Plus className="w-3.5 h-3.5" strokeWidth={2.5} />
                    </Pressable>
                  </motion.div>
                )}
              </AnimatePresence>
            </motion.div>
          )}
        </div>
      </div>
    </div>
  );
}

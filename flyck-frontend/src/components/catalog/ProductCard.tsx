import { useRef, useState } from "react";
import { Minus, Plus, ChevronDown, Bell, BellOff } from "lucide-react";
import type { CatalogProductCard, VariantOption } from "../../types/catalog";
import { subscribeRestock, unsubscribeRestock } from "../../api/replenishment";
import AnimatedNumber from "../ui/AnimatedNumber";
import ProductMedia from "./ProductMedia";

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
 * Single accent reserved for discount pill & active quick-add stepper.
 */
export default function ProductCard({
  product,
  getCartQty,
  onUpdateCart,
  onOpenDetail,
  compact = false,
  eager = false,
}: ProductCardProps) {
  const cardRef = useRef<HTMLElement | null>(null);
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

  const activeVariant: VariantOption | null =
    product.variants?.find((v) => v.sku === selectedVariantSku) ?? null;

  const activeSku = activeVariant?.sku ?? product.sku;
  const activeUnit =
    activeVariant?.unit ?? product.packSizeDisplay ?? product.unit;
  const activeUnitPrice =
    activeVariant?.unitPriceLabel ?? product.unitPriceLabel;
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

  const quietBadge = product.sponsored
    ? product.sponsorTag || "Sponsored"
    : activeClearancePct
      ? `CLEARANCE ${activeClearancePct}% OFF`
      : activeDiscount > 0
        ? `${activeDiscount}% OFF`
        : null;

  const metaLine = activeUnitPrice
    ? activeUnitPrice
    : product.variants && product.variants.length > 1
      ? `${product.variants.length} pack sizes`
      : activeStock > 0 && activeStock <= 4
        ? `Only ${activeStock} left`
        : product.shortHighlight || null;

  const handleOpen = () => {
    const rect = cardRef.current?.getBoundingClientRect() ?? null;
    onOpenDetail(activeVariant?.slug ?? product.slug ?? activeSku, rect);
  };

  return (
    <article
      ref={cardRef}
      data-flip-key={product.sku}
      className={`apple-card rounded-[20px] p-3 flex flex-col justify-between transition-colors hover:bg-[var(--surface-2)] ${
        compact ? "w-[164px] sm:w-[184px] shrink-0" : ""
      }`}
    >
      <div>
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
                  ? `Restocking • ${restockEtaLabel}`
                  : "Restocking soon"
                : "Out of stock"}
            </div>
          )}
        </div>

        {/* Clean Metadata Below Photo */}
        <div className="mt-3 space-y-1">
          <div className="flex items-center justify-between gap-2">
            {product.brand ? (
              <div className="text-[11px] font-medium text-[var(--ink-secondary)] truncate">
                {product.brand}
              </div>
            ) : (
              <span />
            )}
            <span className="text-[11px] font-semibold text-[var(--ink-primary)] tabular-nums shrink-0">
              {activeUnit}
            </span>
          </div>

          <h3
            onClick={handleOpen}
            className="text-[13px] font-semibold leading-snug text-[var(--ink-primary)] line-clamp-2 min-h-[2.25rem] cursor-pointer hover:opacity-80"
          >
            {product.name}
          </h3>

          {product.variants && product.variants.length > 1 ? (
            <div className="relative inline-block max-w-full">
              <select
                aria-label={`Select pack size for ${product.name}`}
                value={activeSku}
                onChange={(e) => setSelectedVariantSku(e.target.value)}
                className="appearance-none pr-6 pl-2 py-0.5 rounded-full text-[11px] font-medium bg-[var(--surface-3)] text-[var(--ink-secondary)] border border-[var(--border-subtle)] cursor-pointer focus:outline-none tabular-nums"
              >
                {product.variants.map((v) => (
                  <option key={v.sku} value={v.sku}>
                    {v.unit} — ₹{Number(v.clearancePrice ?? v.sellingPrice).toFixed(0)}
                  </option>
                ))}
              </select>
              <ChevronDown className="w-3 h-3 text-[var(--ink-muted)] pointer-events-none absolute right-2 top-1/2 -translate-y-1/2" />
            </div>
          ) : metaLine ? (
            <div className="text-[11px] text-[var(--ink-muted)] truncate tabular-nums">
              {metaLine}
            </div>
          ) : (
            <div className="h-4" aria-hidden="true" />
          )}
        </div>
      </div>

      {/* Bottom Price + Expanding Add/Stepper Row */}
      <div className="mt-3 pt-2 border-t apple-hairline flex items-center justify-between gap-2">
        <div className="tabular-nums leading-tight">
          <div className="text-[14px] font-bold text-[var(--ink-primary)]">
            <AnimatedNumber
              value={activePrice}
              decimals={Number.isInteger(activePrice) ? 0 : 2}
              prefix="₹"
            />
          </div>
          {activeMrp > activePrice && (
            <div className="text-[11px] text-[var(--ink-muted)] line-through">
              ₹{activeMrp.toFixed(0)}
            </div>
          )}
        </div>

        {!inStock ? (
          <button
            type="button"
            disabled={notifyBusy}
            onClick={() => void handleToggleNotify()}
            aria-label={notifySubscribed ? "Cancel restock alert" : "Notify me when back in stock"}
            className={`btn-tactile h-9 px-2.5 rounded-full text-[11px] font-semibold inline-flex items-center gap-1 cursor-pointer disabled:opacity-50 ${
              notifySubscribed
                ? "bg-[var(--accent)] text-[var(--accent-ink)]"
                : "border border-[var(--border-strong)] bg-[var(--surface-2)] text-[var(--ink-primary)]"
            }`}
          >
            {notifySubscribed ? <BellOff className="w-3 h-3" /> : <Bell className="w-3 h-3" />}
            {notifySubscribed ? "Alert on" : "Notify me"}
          </button>
        ) : qty === 0 ? (
          <button
            type="button"
            onClick={() =>
              onUpdateCart(
                activeSku,
                1,
                product.name,
                activeSku === product.sku ? product.batches?.[0]?.batchId : undefined,
              )
            }
            className="btn-tactile h-9 min-w-[68px] px-3 rounded-full border border-[var(--border-strong)] bg-[var(--surface-2)] text-[var(--ink-primary)] hover:bg-[var(--accent)] hover:border-[var(--accent)] hover:text-[var(--accent-ink)] text-xs font-bold cursor-pointer"
          >
            + Add
          </button>
        ) : (
          <div className="h-9 inline-flex items-center gap-1 px-1 rounded-full apple-btn-primary">
            <button
              type="button"
              aria-label={`Decrease quantity of ${product.name}`}
              onClick={() => onUpdateCart(activeSku, qty - 1)}
              className="btn-tactile w-7 h-7 flex items-center justify-center rounded-full hover:bg-black/10 cursor-pointer"
            >
              <Minus className="w-3.5 h-3.5" />
            </button>
            <AnimatedNumber
              value={qty}
              durationMs={180}
              className="text-xs font-bold min-w-[16px] text-center"
            />
            <button
              type="button"
              disabled={qty >= activeStock}
              aria-label={`Increase quantity of ${product.name}`}
              onClick={() => onUpdateCart(activeSku, qty + 1)}
              className="btn-tactile w-7 h-7 flex items-center justify-center rounded-full hover:bg-black/10 cursor-pointer disabled:opacity-40"
            >
              <Plus className="w-3.5 h-3.5" />
            </button>
          </div>
        )}
      </div>
    </article>
  );
}

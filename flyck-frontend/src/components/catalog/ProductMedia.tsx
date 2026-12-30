import { useState } from "react";
import {
  Apple,
  Baby,
  Bone,
  Coffee,
  Cookie,
  CupSoda,
  Drumstick,
  Flame,
  HeartPulse,
  LampDesk,
  Milk,
  Package,
  Pill,
  Salad,
  Sandwich,
  ShoppingBasket,
  Sparkles,
  SprayCan,
  Utensils,
  Wheat,
} from "lucide-react";
import { isRasterPackshot, resolveProductImageUrl } from "../../lib/media";

interface ProductMediaProps {
  imageKey?: string | null;
  imageUrl?: string | null;
  categorySlug?: string | null;
  alt: string;
  size?: number;
  eager?: boolean;
  className?: string;
  imgClassName?: string;
  iconSizeClass?: string;
  outOfStock?: boolean;
}

function renderCategoryIcon(categorySlug: string | null | undefined, className: string) {
  const s = (categorySlug ?? "").toLowerCase();
  const props = { className, strokeWidth: 1.5 };
  if (s.includes("vegetable") || s.includes("fruit")) return <Apple {...props} />;
  if (s.includes("dairy") || s.includes("milk")) return <Milk {...props} />;
  if (s.includes("atta") || s.includes("rice") || s.includes("dal") || s.includes("pantry"))
    return <Wheat {...props} />;
  if (s.includes("masala") || s.includes("oil")) return <Flame {...props} />;
  if (s.includes("munchie") || s.includes("chip") || s.includes("snack")) return <Cookie {...props} />;
  if (s.includes("cold-drink") || s.includes("juice")) return <CupSoda {...props} />;
  if (s.includes("tea") || s.includes("coffee")) return <Coffee {...props} />;
  if (s.includes("instant") || s.includes("frozen")) return <Utensils {...props} />;
  if (s.includes("bakery") || s.includes("biscuit")) return <Sandwich {...props} />;
  if (s.includes("sweet") || s.includes("chocolate")) return <Sparkles {...props} />;
  if (s.includes("sauce") || s.includes("spread")) return <ShoppingBasket {...props} />;
  if (s.includes("chicken") || s.includes("meat") || s.includes("fish")) return <Drumstick {...props} />;
  if (s.includes("organic") || s.includes("breakfast")) return <Salad {...props} />;
  if (s.includes("personal-care") || s.includes("grooming")) return <HeartPulse {...props} />;
  if (s.includes("cleaning")) return <SprayCan {...props} />;
  if (s.includes("home") || s.includes("office")) return <LampDesk {...props} />;
  if (s.includes("baby")) return <Baby {...props} />;
  if (s.includes("pharma") || s.includes("wellness")) return <Pill {...props} />;
  if (s.includes("pet")) return <Bone {...props} />;
  return <Package {...props} />;
}

/**
 * Studio-framed product image plate with:
 * - explicit width/height + aspect-square (zero CLS)
 * - lazy/eager + async decoding
 * - smooth opacity crossfade from subtle skeleton on load
 * - calm monochrome category-icon fallback when assetKey is null or fails to load
 * - harmonious dark (#1C1D20) & light (#F2F4F1) plate blending for packshots
 */
export default function ProductMedia({
  imageKey,
  imageUrl,
  categorySlug,
  alt,
  size = 400,
  eager = false,
  className = "",
  imgClassName = "",
  iconSizeClass = "w-9 h-9",
  outOfStock = false,
}: ProductMediaProps) {
  const resolved = resolveProductImageUrl(imageKey, imageUrl);
  const hasRealPhoto = isRasterPackshot(resolved);
  const [failedSrc, setFailedSrc] = useState<string | null>(null);
  const [loadedSrc, setLoadedSrc] = useState<string | null>(null);

  const showImg = Boolean(hasRealPhoto && resolved && failedSrc !== resolved);
  const isLoaded = showImg && loadedSrc === resolved;

  return (
    <div
      className={`relative aspect-square w-full overflow-hidden flex items-center justify-center bg-[var(--surface-3)] ${className}`}
    >
      {showImg && resolved ? (
        <>
          {!isLoaded && (
            <div
              aria-hidden="true"
              className="skeleton-shimmer absolute inset-0"
            />
          )}
          <img
            src={resolved}
            alt={alt}
            width={size}
            height={size}
            loading={eager ? "eager" : "lazy"}
            decoding="async"
            onLoad={() => setLoadedSrc(resolved)}
            onError={() => setFailedSrc(resolved)}
            className={`w-full h-full object-contain transition-opacity duration-250 ease-out ${
              isLoaded ? "opacity-100" : "opacity-0"
            } ${outOfStock ? "grayscale opacity-60" : ""} ${imgClassName}`}
          />
        </>
      ) : (
        <div
          aria-label={`${alt} placeholder`}
          className={`flex flex-col items-center justify-center text-[var(--ink-muted)] transition-opacity ${
            outOfStock ? "opacity-40" : "opacity-75"
          }`}
        >
          {renderCategoryIcon(categorySlug, iconSizeClass)}
        </div>
      )}
    </div>
  );
}

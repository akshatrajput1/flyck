import { useState } from "react";
import { isRasterPackshot, resolveProductImageUrl } from "../../lib/media";
import { iconFor, tintClassFor } from "./categoryVisuals";

interface ProductMediaProps {
  imageKey?: string | null;
  imageUrl?: string | null;
  categorySlug?: string | null;
  subCategorySlug?: string | null;
  alt: string;
  size?: number;
  eager?: boolean;
  className?: string;
  imgClassName?: string;
  iconSizeClass?: string;
  outOfStock?: boolean;
}

/**
 * Studio-framed product image plate with:
 * - explicit width/height + aspect-square (zero CLS)
 * - lazy/eager + async decoding
 * - smooth opacity crossfade from a skeleton on load
 * - fallback with an icon that matches the product (name first, then subcategory, then
 *   category) on a soft earthy tint, when there is no photo or it fails to load
 */
export default function ProductMedia({
  imageKey,
  imageUrl,
  categorySlug,
  subCategorySlug,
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

  const FallbackIcon = iconFor(alt, subCategorySlug, categorySlug);
  const backdrop = showImg ? "bg-[var(--surface-3)]" : tintClassFor(categorySlug ?? alt);

  return (
    <div
      className={`relative aspect-square w-full overflow-hidden flex items-center justify-center ${backdrop} ${className}`}
    >
      {showImg && resolved ? (
        <>
          {!isLoaded && <div aria-hidden="true" className="skeleton-shimmer absolute inset-0" />}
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
          role="img"
          aria-label={`${alt} placeholder`}
          className={`flex items-center justify-center text-[var(--brand-ink)] ${
            outOfStock ? "opacity-40" : "opacity-80"
          }`}
        >
          <FallbackIcon className={iconSizeClass} strokeWidth={1.5} />
        </div>
      )}
    </div>
  );
}

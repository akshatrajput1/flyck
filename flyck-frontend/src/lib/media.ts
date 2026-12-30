const DEFAULT_MEDIA_BASE = "/images/products";

const rawBase =
  typeof import.meta.env.VITE_MEDIA_BASE_URL === "string"
    ? import.meta.env.VITE_MEDIA_BASE_URL.trim()
    : "";

export const MEDIA_BASE_URL = (rawBase || DEFAULT_MEDIA_BASE).replace(/\/+$/, "");

const BROKEN_LEGACY_PATHS = new Set(["/products/categories/default.webp"]);

/**
 * Storage-agnostic product image URL resolver.
 * DB stores only normalized relative asset keys (e.g. `dairy-bread/amul-taaza-toned-milk-433b828c.webp`).
 * Switching between local `/images/products` and Cloudflare R2 / CDN requires only `VITE_MEDIA_BASE_URL`.
 */
export function resolveProductImageUrl(
  imageKey?: string | null,
  legacyImageUrl?: string | null,
): string | null {
  if (imageKey && imageKey.trim()) {
    const cleanKey = imageKey.trim().replace(/^\/+/, "");
    if (!cleanKey.includes("..") && !cleanKey.includes("://")) {
      return `${MEDIA_BASE_URL}/${cleanKey}`;
    }
  }

  if (legacyImageUrl && legacyImageUrl.trim()) {
    const url = legacyImageUrl.trim();
    if (BROKEN_LEGACY_PATHS.has(url)) {
      return null;
    }
    // Keep internal studio SVG paths like /catalog/dept-*.svg or valid http(s)/root-relative URLs
    if (
      url.startsWith("/") ||
      url.startsWith("https://") ||
      url.startsWith("http://")
    ) {
      return url;
    }
  }

  return null;
}

export function isRasterPackshot(resolvedUrl: string | null): boolean {
  if (!resolvedUrl) return false;
  return !resolvedUrl.toLowerCase().endsWith(".svg");
}

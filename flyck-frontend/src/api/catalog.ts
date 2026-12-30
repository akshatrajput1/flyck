import type {
  CatalogSuggestResponse,
  CategoryDepartment,
  PagedCatalogResponse,
  ProductDetailResponse,
} from "../types/catalog";
import { getAccessToken, SERVER_ROOT } from "./client";

async function catalogFetch<T>(path: string): Promise<T> {
  const token = getAccessToken();

  const res = await fetch(`${SERVER_ROOT}${path}`, {
    credentials: "include",
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  const text = await res.text();
  const data: unknown = text ? JSON.parse(text) : null;
  if (!res.ok) {
    const errObj = data as { error?: string; details?: string } | null;
    throw new Error(
      errObj?.error || errObj?.details || `Catalog request failed (${res.status})`,
    );
  }
  return data as T;
}

export interface CatalogQueryParams {
  storeId: number;
  page?: number;
  size?: number;
  category?: string;
  subCategory?: string;
  brand?: string;
  dietary?: string;
  inStock?: boolean;
  hasDiscount?: boolean;
  highProtein?: boolean;
  priceMin?: number;
  priceMax?: number;
  sort?: string;
  q?: string;
}

export function fetchCategories(
  storeId: number,
): Promise<CategoryDepartment[]> {
  return catalogFetch<CategoryDepartment[]>(
    `/api/catalog/categories?storeId=${storeId}`,
  );
}

export function fetchProducts(
  params: CatalogQueryParams,
): Promise<PagedCatalogResponse> {
  const qs = new URLSearchParams();
  qs.set("storeId", String(params.storeId));
  qs.set("page", String(params.page ?? 0));
  qs.set("size", String(params.size ?? 24));
  if (params.category && params.category !== "ALL") {
    qs.set("category", params.category);
  }
  if (params.subCategory && params.subCategory !== "ALL") {
    qs.set("subCategory", params.subCategory);
  }
  if (params.brand && params.brand !== "ALL") {
    qs.set("brand", params.brand);
  }
  if (params.dietary && params.dietary !== "ALL") {
    qs.set("dietary", params.dietary);
  }
  if (params.inStock) qs.set("inStock", "true");
  if (params.hasDiscount) qs.set("hasDiscount", "true");
  if (params.highProtein) qs.set("highProtein", "true");
  if (params.priceMin != null) qs.set("priceMin", String(params.priceMin));
  if (params.priceMax != null) qs.set("priceMax", String(params.priceMax));
  if (params.sort) qs.set("sort", params.sort);
  if (params.q?.trim()) qs.set("q", params.q.trim());

  return catalogFetch<PagedCatalogResponse>(
    `/api/catalog/products?${qs.toString()}`,
  );
}

export function suggestCatalog(
  storeId: number,
  q: string,
): Promise<CatalogSuggestResponse> {
  const qs = new URLSearchParams({ storeId: String(storeId), q });
  return catalogFetch<CatalogSuggestResponse>(
    `/api/catalog/suggest?${qs.toString()}`,
  );
}

export function fetchProductDetail(
  storeId: number,
  slugOrId: string,
): Promise<ProductDetailResponse> {
  return catalogFetch<ProductDetailResponse>(
    `/api/catalog/products/${encodeURIComponent(slugOrId)}?storeId=${storeId}`,
  );
}

import type { BatchOption } from "./flyck";

export interface SubCategory {
  name: string;
  slug: string;
  skuCount: number;
}

export interface CategoryDepartment {
  name: string;
  slug: string;
  imageUrl: string;
  skuCount: number;
  subCategories: SubCategory[];
}

export interface VariantOption {
  id: number;
  sku: string;
  slug: string;
  unit: string;
  unitPriceLabel?: string | null;
  mrp: number;
  sellingPrice: number;
  discountPercent: number;
  availableStock: number;
  clearanceDiscountPct?: number | null;
  clearancePrice?: number | string | null;
}

export interface CatalogProductCard {
  id: number;
  storeId: number;
  sku: string;
  slug: string;
  name: string;
  brand?: string | null;
  category: string;
  categorySlug: string;
  subCategory?: string | null;
  subCategorySlug?: string | null;
  variantGroupId?: string | null;
  unit: string;
  packSizeDisplay?: string | null;
  unitValue?: number | null;
  unitLabel?: string | null;
  unitPriceLabel?: string | null;
  shortHighlight?: string | null;
  mrp: number;
  sellingPrice: number;
  discountPercent: number;
  dietaryType: string;
  proteinGrams: number;
  calories: number;
  allergens: string;
  sponsored: boolean;
  sponsorTag?: string | null;
  bestseller: boolean;
  availableStock: number;
  inStock: boolean;
  imageKey?: string | null;
  imageUrl?: string | null;
  imageSource?: string | null;
  imageLicense?: string | null;
  imageAttribution?: string | null;
  restockStatus?: string | null;
  expectedRestockEta?: string | null;
  notifySubscribed?: boolean;
  variants: VariantOption[];
  batches: BatchOption[];
  clearanceDiscountPct?: number | null;
  clearancePrice?: number | string | null;
  preferredVariantSku?: string | null;
}

export interface PagedCatalogResponse {
  content: CatalogProductCard[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  hasNext: boolean;
  availableBrands: string[];
}

export interface SuggestCategory {
  name: string;
  slug: string;
  parentCategory: string;
  parentSlug: string;
}

export interface SuggestSku {
  id: number;
  sku: string;
  slug: string;
  name: string;
  brand?: string | null;
  category: string;
  categorySlug: string;
  unit: string;
  packSizeDisplay?: string | null;
  mrp: number;
  sellingPrice: number;
  availableStock: number;
  imageKey?: string | null;
  imageUrl?: string | null;
}

export interface CatalogSuggestResponse {
  query: string;
  categories: SuggestCategory[];
  brands: string[];
  products: SuggestSku[];
}

export interface ProductDetailResponse {
  product: CatalogProductCard;
  description: string;
  gstRate: number;
  carbsGrams: number;
  fatGrams: number;
  ingredients?: string | null;
  nutritionInfo?: string | null;
  shelfLife?: string | null;
  storageInfo?: string | null;
  countryOfOrigin?: string | null;
  dataSource?: string | null;
  substitutes: CatalogProductCard[];
}

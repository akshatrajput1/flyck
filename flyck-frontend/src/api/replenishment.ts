import { apiFetch } from "./client";

export type PoStatus =
  | "AUTO_CREATED"
  | "APPROVED"
  | "IN_TRANSIT"
  | "PARTIALLY_RECEIVED"
  | "RECEIVED"
  | "CANCELLED";

export type TriggerReason = "SALE" | "DAMAGE_WRITEOFF" | "EXPIRY_QUARANTINE" | "MANUAL";

export interface PurchaseOrderDto {
  id: number;
  poNumber: string;
  storeId: number;
  supplierId?: number | null;
  supplierName: string;
  sku: string;
  productName: string;
  orderedQuantity: number;
  receivedQty: number;
  remainingQty: number;
  unitCost: number;
  lineValue: number;
  expectedEta?: string | null;
  triggerReason: TriggerReason;
  status: PoStatus;
  createdAt?: string | null;
  approvedAt?: string | null;
  receivedAt?: string | null;
  updatedAt?: string | null;
}

export interface ReplenishmentKpis {
  stockoutSkus: number;
  openPoCount: number;
  inTransitPoCount: number;
  inTransitValueInr: number;
  avgFillRatePercent: number;
}

export interface SupplierDto {
  id: number;
  name: string;
  contactEmail: string;
  leadTimeMinutes: number;
  active: boolean;
}

export interface PageResponse<T> {
  content: T[];
  totalElements: number;
  totalPages: number;
  number: number;
  size: number;
}

export function fetchReplenishmentKpis(storeId?: number) {
  const qs = storeId ? `?storeId=${storeId}` : "";
  return apiFetch<ReplenishmentKpis>(`/admin/replenishment/kpis${qs}`);
}

export function fetchPurchaseOrders(params: {
  storeId?: number;
  status?: PoStatus | "ALL";
  page?: number;
  size?: number;
}) {
  const sp = new URLSearchParams();
  if (params.storeId) sp.set("storeId", String(params.storeId));
  if (params.status && params.status !== "ALL") sp.set("status", params.status);
  sp.set("page", String(params.page ?? 0));
  sp.set("size", String(params.size ?? 25));
  return apiFetch<PageResponse<PurchaseOrderDto>>(`/admin/purchase-orders?${sp.toString()}`);
}

export function fetchSuppliers() {
  return apiFetch<SupplierDto[]>("/admin/suppliers");
}

export function createManualPo(payload: {
  storeId: number;
  sku: string;
  supplierId?: number;
  orderedQuantity: number;
  unitCost?: number;
  etaMinutes?: number;
}) {
  return apiFetch<PurchaseOrderDto>("/admin/purchase-orders", {
    method: "POST",
    body: JSON.stringify(payload),
  });
}

export function approvePo(poNumber: string) {
  return apiFetch<PurchaseOrderDto>(`/admin/purchase-orders/${encodeURIComponent(poNumber)}/approve`, {
    method: "POST",
  });
}

export function markPoInTransit(poNumber: string, etaMinutes: number) {
  return apiFetch<PurchaseOrderDto>(`/admin/purchase-orders/${encodeURIComponent(poNumber)}/in-transit`, {
    method: "POST",
    body: JSON.stringify({ etaMinutes }),
  });
}

export function cancelPo(poNumber: string) {
  return apiFetch<PurchaseOrderDto>(`/admin/purchase-orders/${encodeURIComponent(poNumber)}/cancel`, {
    method: "POST",
  });
}

export function receivePoGrn(
  poNumber: string,
  payload: {
    receivedQty: number;
    expiryDate: string;
    unitCost?: number;
    batchCode?: string;
    ripenessTag?: string;
  },
) {
  return apiFetch<PurchaseOrderDto>(`/admin/purchase-orders/${encodeURIComponent(poNumber)}/grn`, {
    method: "POST",
    body: JSON.stringify(payload),
  });
}

export interface ExpiringBatchDto {
  batchId: number;
  storeId: number;
  sku: string;
  productName: string;
  batchCode: string;
  expiryDate: string;
  daysToExpiry: number;
  availableQuantity: number;
  unitCost: number | string | null;
  sellingPrice: number | string | null;
  clearanceDiscountPct?: number | null;
  clearancePrice?: number | string | null;
  freshnessLabel: string;
}

export function fetchExpiringSoonBatches(storeId?: number) {
  const qs = storeId ? `?storeId=${storeId}` : "";
  return apiFetch<ExpiringBatchDto[]>(`/admin/replenishment/expiring-soon${qs}`);
}

export function applyClearanceMarkdown(batchId: number, discountPct: number) {
  return apiFetch<ExpiringBatchDto>(
    `/admin/replenishment/batches/${batchId}/clearance`,
    {
      method: "POST",
      body: JSON.stringify({ discountPct }),
    },
  );
}

export function subscribeRestock(storeId: number, sku: string) {
  return apiFetch<{ subscribed: boolean; storeId: number; sku: string }>("/restock-subscriptions", {
    method: "POST",
    body: JSON.stringify({ storeId, sku }),
  });
}

export function unsubscribeRestock(storeId: number, sku: string) {
  return apiFetch<{ subscribed: boolean; storeId: number; sku: string }>(
    `/restock-subscriptions?storeId=${storeId}&sku=${encodeURIComponent(sku)}`,
    { method: "DELETE" },
  );
}

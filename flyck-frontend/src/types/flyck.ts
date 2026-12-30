export type UserRole = "CUSTOMER" | "ADMIN" | "PICKER" | "RIDER";
export type PaymentMethod = "ONLINE" | "COD";
export type PaymentStatus = "PENDING" | "PAID" | "FAILED" | "REFUNDED";
export type DietaryType = "VEG" | "NON_VEG" | "EGG" | "NA";
export type AddressLabel = "HOME" | "WORK" | "OTHER";
export type OrderStatus =
  | "PAYMENT_PENDING"
  | "PLACED"
  | "PICKING"
  | "PACKED"
  | "OUT_FOR_DELIVERY"
  | "DELIVERED"
  | "CANCELLED";
export type PoStatus = "CREATED" | "IN_TRANSIT" | "RECEIVED";

export type PickItemStatus =
  | "PENDING"
  | "PICKED"
  | "SUBSTITUTED"
  | "UNAVAILABLE_REFUNDED";

export type TicketIssueType =
  | "MISSING_ITEM"
  | "DAMAGED_ITEM"
  | "EXPIRED_ITEM"
  | "WRONG_ITEM"
  | "LATE_DELIVERY";

export type TicketStatus =
  | "OPEN"
  | "VIDEO_CHALLENGE_REQUIRED"
  | "AUTO_REFUNDED"
  | "RESOLVED"
  | "REJECTED";

export interface BatchOption {
  batchId: number;
  batchCode: string;
  expiryDate: string;
  ripenessTag: string;
  freshnessTag: string;
  availableQuantity: number;
  clearanceDiscountPct?: number | null;
  clearancePrice?: number | string | null;
}

export interface PickerManifestItem {
  itemId: number;
  sku: string;
  productName: string;
  unit: string;
  quantity: number;
  unitPrice: number;
  lineTotal: number;
  binLocation: string;
  pickStatus: PickItemStatus;
  substitutedSku?: string | null;
  substitutedProductName?: string | null;
  batchId?: number | null;
  freshnessTag?: string | null;
  expectedBatchCode?: string | null;
  verifiedBatchCode?: string | null;
  batchVerified?: boolean;
  suggestedSubstitutes: StoreCatalogItem[];
}

export interface PickerManifest {
  orderReference: string;
  storeId: number;
  status: OrderStatus;
  totalAmount: number;
  refundedAmount: number;
  packedBagPhotoUrl?: string | null;
  createdAt: string;
  slaDeadline: string;
  items: PickerManifestItem[];
}

export interface SupportTicket {
  id: number;
  ticketRef: string;
  orderReference: string;
  customerId: number;
  sku?: string | null;
  productName?: string | null;
  issueType: TicketIssueType;
  description?: string | null;
  refundAmount: number;
  status: TicketStatus;
  resolutionNote?: string | null;
  catalogPhotoUrl?: string | null;
  packedBagPhotoUrl?: string | null;
  deliveryPhotoUrl?: string | null;
  claimPhotoKey?: string | null;
  claimPhotoUrl?: string | null;
  rotationVideoKey?: string | null;
  rotationVideoUrl?: string | null;
  exifDeviceModel?: string | null;
  exifCapturedAt?: string | null;
  exifVerified?: boolean | null;
  imagePhash?: string | null;
  phashDuplicateFlag?: boolean | null;
  phashMinDistance?: number | null;
  aiProvenanceScore?: number | null;
  aiTamperFlag?: boolean | null;
  multimodalVerdict?: string | null;
  riskScore?: number | null;
  riskTier?: string | null;
  requiresVideoChallenge?: boolean | null;
  aiSummary?: string | null;
  aiIntent?: string | null;
  aiPriority?: string | null;
  riskFlag?: string | null;
  toolTraceJson?: string | null;
  chatSessionId?: number | null;
  createdAt: string;
}

export interface SupportTranscriptMessage {
  role: string;
  content: string;
  createdAt?: string | null;
}

/** Admin Support Queue row: SupportTicket + AI triage fields + transcript preview. */
export interface AdminSupportTicket {
  id: number;
  ticketRef: string;
  orderReference: string;
  customerId: number;
  sku?: string | null;
  productName?: string | null;
  issueType: string;
  description?: string | null;
  refundAmount: number;
  status: string;
  resolutionNote?: string | null;
  catalogPhotoUrl?: string | null;
  packedBagPhotoUrl?: string | null;
  deliveryPhotoUrl?: string | null;
  claimPhotoKey?: string | null;
  claimPhotoUrl?: string | null;
  rotationVideoKey?: string | null;
  rotationVideoUrl?: string | null;
  exifDeviceModel?: string | null;
  exifCapturedAt?: string | null;
  exifVerified?: boolean | null;
  imagePhash?: string | null;
  phashDuplicateFlag?: boolean | null;
  phashMinDistance?: number | null;
  aiProvenanceScore?: number | null;
  aiTamperFlag?: boolean | null;
  multimodalVerdict?: string | null;
  riskScore?: number | null;
  riskTier?: string | null;
  requiresVideoChallenge?: boolean | null;
  aiSummary?: string | null;
  aiIntent?: string | null;
  aiPriority?: string | null;
  riskFlag?: string | null;
  toolTraceJson?: string | null;
  chatSessionId?: number | null;
  transcript?: SupportTranscriptMessage[];
  createdAt: string;
}

export interface AdminSupportEvent {
  type: string;
  ticketRef: string;
  orderReference?: string | null;
  customerId?: number | null;
  priority?: string | null;
  riskFlag?: string | null;
  summary?: string | null;
  status?: string | null;
  timestamp?: string | null;
}

export interface SupportPolicySource {
  topic: string;
  title: string;
  score: number;
}

export interface SupportOrderStatusCard {
  type: "order_status";
  orderReference: string;
  status: string;
  paymentStatus?: string | null;
  paymentMethod?: string | null;
  totalAmount: number;
  refundedAmount: number;
  itemCount: number;
  etaText: string;
  cancellable: boolean;
  invoiceAvailable: boolean;
  delivered: boolean;
  createdAt?: string | null;
}

export interface SupportRestockEtaCard {
  type: "restock_eta";
  sku?: string | null;
  productName?: string | null;
  inStock: boolean;
  availableStock: number;
  restockStatus: string;
  openPoQuantity: number;
  expectedEta?: string | null;
  message: string;
}

export interface SupportRefundStatusCard {
  type: "refund_status";
  orderReference?: string | null;
  paymentStatus?: string | null;
  refundedAmount: number;
  refundStatus: string;
  refundId?: string | null;
  message: string;
}

export interface SupportInvoiceCard {
  type: "invoice";
  orderReference?: string | null;
  available: boolean;
  downloadPath?: string | null;
  message: string;
}

export interface SupportCancelConfirmCard {
  type: "cancel_confirm";
  orderReference?: string | null;
  cancellable: boolean;
  orderStatus?: string | null;
  refundPreview: number;
  confirmEndpoint?: string | null;
  confirmLabel?: string | null;
  message: string;
}

export interface SupportClaimPromptCard {
  type: "claim_prompt";
  orderReference?: string | null;
  sku?: string | null;
  productName?: string | null;
  issueType?: string | null;
  eligible: boolean;
  prompt?: string | null;
  uploadEndpoint?: string | null;
  videoEndpoint?: string | null;
  mediaCategory?: string | null;
  message: string;
}

export interface SupportTicketCard {
  type: "ticket";
  ticketRef: string;
  orderReference?: string | null;
  issueType?: string | null;
  status?: string | null;
  refundAmount?: number | null;
  aiSummary?: string | null;
  aiIntent?: string | null;
  aiPriority?: string | null;
  riskFlag?: string | null;
  resolutionNote?: string | null;
  createdAt?: string | null;
}

export interface SupportTicketListCard {
  type: "ticket_list";
  tickets: SupportTicketCard[];
  count: number;
}

export interface SupportEscalationProposalCard {
  type: "escalation";
  priority?: string | null;
  riskFlag?: string | null;
  reasons?: string[];
  ticketRef?: string | null;
  message: string;
}

export type SupportCard =
  | SupportOrderStatusCard
  | SupportRestockEtaCard
  | SupportRefundStatusCard
  | SupportInvoiceCard
  | SupportCancelConfirmCard
  | SupportClaimPromptCard
  | SupportTicketCard
  | SupportTicketListCard
  | SupportEscalationProposalCard;

export interface SupportTurnResponse {
  sessionId: number;
  sessionStatus: string;
  reply: string;
  fallback: boolean;
  fallbackReason?: string | null;
  cards: SupportCard[];
  sources: SupportPolicySource[];
  priority?: string | null;
  riskFlag?: string | null;
  escalated: boolean;
  ticketRef?: string | null;
  suggestedPrompts?: string[];
  createdAt: string;
}

export interface SupportSessionResponse {
  sessionId: number;
  status: string;
  activeOrderRef?: string | null;
  escalatedTicketId?: number | null;
}

export interface AuthResponse {
  token: string;
  userId: number;
  name: string;
  role: UserRole;
  assignedStoreId: number | null;
}

export interface RegisterPayload {
  name: string;
  email: string;
  phone: string;
  password: string;
  role: UserRole;
  assignedStoreId: number | null;
  vehicleNumber: string | null;
}

export interface DarkStore {
  id: number;
  name: string;
  area: string;
  latitude: number;
  longitude: number;
  serviceRadiusKm: number;
  servicePolygonWkt?: string | null;
  active: boolean;
  open?: boolean;
  surgeFee?: number;
  surgeReason?: string | null;
}

export interface NearestStoreResponse {
  store: DarkStore;
  distanceKm: number;
  estimatedDeliveryMinutes: number;
  polygonMatched?: boolean;
  postGisActive?: boolean;
  servicePolygon?: [number, number][];
}

export interface StoreCatalogItem {
  storeId: number;
  sku: string;
  name: string;
  brand?: string | null;
  description?: string | null;
  category: string;
  unit: string;
  mrp: number;
  sellingPrice: number;
  discountPercent: number;
  dietaryType: DietaryType;
  bestseller: boolean;
  binLocation?: string | null;
  availableStock: number;
  inStock: boolean;
  imageUrl: string | null;
  gstRate?: number;
  proteinGrams?: number;
  calories?: number;
  allergens?: string;
  sponsored?: boolean;
  sponsorTag?: string | null;
  batches?: BatchOption[];
}

export interface CustomerAddress {
  id: number;
  userId: number;
  label: AddressLabel;
  flatOrHouse: string;
  streetArea: string;
  landmark?: string | null;
  latitude: number;
  longitude: number;
  isDefault: boolean;
}

export interface Coupon {
  id: number;
  code: string;
  title: string;
  discountType: "FLAT" | "PERCENT";
  discountValue: number;
  maxDiscount?: number | null;
  minOrderAmount: number;
  active: boolean;
}

export interface BillPreview {
  totalUnits: number;
  itemTotal: number;
  taxIncludedAmount?: number;
  mrpSavings: number;
  deliveryFee: number;
  freeDeliveryThreshold: number;
  amountForFreeDelivery: number;
  handlingFee: number;
  smallCartFee: number;
  surgeFee: number;
  surgeReason?: string | null;
  discountAmount: number;
  appliedCoupon?: string | null;
  couponMessage?: string | null;
  bestPerkApplied?: string | null;
  riderTip: number;
  grandTotal: number;
}

export interface CartQuote {
  quoteId: string;
  customerId: number;
  storeId: number;
  items: Array<{
    sku: string;
    productName: string;
    unit: string;
    quantity: number;
    unitPrice: number;
    lineTotal: number;
    batchId?: number | null;
    freshnessTag?: string | null;
  }>;
  itemTotal: number;
  taxIncludedAmount: number;
  mrpSavings: number;
  deliveryFee: number;
  handlingFee: number;
  smallCartFee: number;
  surgeFee: number;
  discountAmount: number;
  appliedCoupon?: string | null;
  bestPerkApplied?: string | null;
  riderTip: number;
  grandTotal: number;
  createdAtIso: string;
  expiresAtIso: string;
  softLockExpiresAtIso: string;
}

export interface CartItem {
  id: number;
  userId: number;
  storeId: number;
  sku: string;
  quantity: number;
  batchId?: number | null;
  freshnessTag?: string | null;
  updatedAt: string;
  productName?: string | null;
  brand?: string | null;
  unit?: string | null;
  packSizeDisplay?: string | null;
  unitPrice?: number | null;
  mrp?: number | null;
  imageKey?: string | null;
  imageUrl?: string | null;
  categorySlug?: string | null;
  availableStock?: number | null;
}

export interface OrderItem {
  id: number;
  sku: string;
  productName: string;
  unit: string;
  quantity: number;
  unitPrice: number;
  lineTotal: number;
  pickStatus?: PickItemStatus;
  substitutedSku?: string | null;
  substitutedProductName?: string | null;
  batchId?: number | null;
  freshnessTag?: string | null;
  verifiedBatchCode?: string | null;
  batchVerified?: boolean;
}

export interface Order {
  id: number;
  orderReference: string;
  customerId: number;
  storeId: number;
  storeLat?: number | null;
  storeLng?: number | null;
  quoteId?: string | null;
  deliveryAddress: string;
  deliveryLat: number;
  deliveryLng: number;
  itemTotal?: number;
  taxIncludedAmount?: number;
  mrpSavings?: number;
  deliveryFee?: number;
  handlingFee?: number;
  smallCartFee?: number;
  surgeFee?: number;
  riderTip?: number;
  discountAmount?: number;
  couponCode?: string | null;
  deliveryInstructions?: string | null;
  cancellationReason?: string | null;
  rating?: number | null;
  reviewComment?: string | null;
  refundedAmount?: number;
  totalAmount: number;
  paymentMethod: PaymentMethod;
  paymentStatus: PaymentStatus;
  paymentTransactionId: string | null;
  status: OrderStatus;
  pickerId: number | null;
  riderId: number | null;
  packedBagPhotoUrl?: string | null;
  deliveryPhotoUrl?: string | null;
  deliveryOtp: string;
  items: OrderItem[];
  createdAt: string;
  updatedAt: string;
}

export interface RiderLocationEvent {
  orderReference: string;
  riderId: number;
  latitude: number;
  longitude: number;
  remainingDistanceKm: number;
  etaMinutes: number;
}

export interface PickerProfile {
  id: number;
  userId: number;
  assignedStoreId: number;
  onShift: boolean;
}

export interface RiderProfile {
  id: number;
  userId: number;
  vehicleNumber: string;
  online: boolean;
  busy: boolean;
  totalDeliveries: number;
  totalBaseEarnings: number;
  totalTipsEarned: number;
}

export interface AdminDashboardMetrics {
  totalOrders: number;
  deliveredOrders: number;
  activeOrders: number;
  totalRevenueInr: number;
  activeDarkStores: number;
  availableRiders: number;
  lowStockSkus: number;
  openPurchaseOrders: number;
}

export interface PurchaseOrder {
  id: number;
  poNumber: string;
  storeId: number;
  sku: string;
  orderedQuantity: number;
  status: PoStatus;
  createdAt: string;
}

export interface ProductMatch {
  sku: string;
  name: string;
  brand?: string | null;
  category: string;
  unit: string;
  mrp: number;
  sellingPrice: number;
  proteinGrams: number;
  dietaryType: string;
  availableStock: number;
  imageUrl?: string | null;
  sponsored: boolean;
  sponsorTag?: string | null;
  baseSimilarity: number;
  finalScore: number;
}

export interface DishIngredientMatch {
  ingredientName: string;
  quantityHint: string;
  core: boolean;
  autoChecked: boolean;
  primaryMatch: ProductMatch | null;
  sponsoredSwap: ProductMatch | null;
}

export interface DishToCartResponse {
  plan: {
    dishName: string;
    servings: number;
    sourceMode: string;
  };
  coreItems: DishIngredientMatch[];
  pantryItems: DishIngredientMatch[];
}

export interface GoalToCartResponse {
  plan: {
    days: number;
    dietaryPreference: string;
    dailyProteinTargetGrams: number;
    maxBudgetInr: number;
    excludedAllergens: string[];
    rawGoal: string;
  };
  selectedItems: Array<{
    sku: string;
    name: string;
    unit: string;
    packs: number;
    unitPrice: number;
    lineCost: number;
    totalProteinGrams: number;
    imageUrl?: string | null;
    sponsored: boolean;
    sponsorTag?: string | null;
  }>;
  totalCostInr: number;
  remainingBudgetInr: number;
  totalProteinGrams: number;
  dailyProteinAchievedGrams: number;
  budgetRespected: boolean;
}

export interface SharedCartSession {
  sessionId: string;
  inviteCode: string;
  storeId: number;
  hostUserId: number;
  hostName: string;
  status: "OPEN" | "PAYMENT_LOCKED" | "SETTLED";
  members: Array<{
    userId: number;
    name: string;
    host: boolean;
  }>;
  items: Array<{
    sku: string;
    productName: string;
    unit: string;
    unitPrice: number;
    quantity: number;
    addedByUserId: number;
    addedByName: string;
  }>;
  lockedQuote: CartQuote | null;
  splitShares: Array<{
    userId: number;
    name: string;
    amountInr: number;
    upiDeepLink: string;
    status: "PENDING" | "PAID";
    paidAtIso?: string | null;
  }>;
  committedOrderReference?: string | null;
  updatedAtIso: string;
}

export interface PresignedUploadResponse {
  objectKey: string;
  uploadUrl: string;
  publicUrl: string;
  storageMode: string;
}

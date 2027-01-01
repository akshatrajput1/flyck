import { lazy, Suspense, useEffect, useState, useCallback, useMemo, useRef } from "react";
import Navbar from "../components/Navbar";
import Footer from "../components/Footer";
import CommandSearchModal from "../components/catalog/CommandSearchModal";
import CategoryBrowser from "../components/catalog/CategoryBrowser";
import ProductCard from "../components/catalog/ProductCard";
import ProductDetailSheet from "../components/catalog/ProductDetailSheet";
import ProductMedia from "../components/catalog/ProductMedia";
import { ActiveOrderMapCard } from "../components/map/ActiveOrderMapCard";
import ConnectedStepper from "../components/ui/ConnectedStepper";
import HoldToConfirmButton from "../components/ui/HoldToConfirmButton";
import MorphIcon from "../components/ui/MorphIcon";
import ElasticScrollContainer from "../components/ui/ElasticScrollContainer";
import { useFlipList } from "../components/ui/useFlipList";
import { AnimatePresence, motion } from "motion/react";
import { Collapse, CountUp, Pressable, ShelfCarousel, dur, ease, spring } from "../motion";
import { formatINR } from "../lib/format";
import { iconFor, tintClassFor } from "../components/catalog/categoryVisuals";

const SupportModal = lazy(() => import("../components/SupportModal"));
const DeliveryPinPickerModal = lazy(
  () => import("../components/customer/DeliveryPinPickerModal"),
);
const AiChefGoalModal = lazy(
  () => import("../components/customer/AiChefGoalModal"),
);
const SharedCartModal = lazy(
  () => import("../components/customer/SharedCartModal"),
);
import {
  Home,
  LayoutGrid,
  Utensils,
  ShoppingBag,
  Clock,
  ChevronRight,
  MapPin,
  Minus,
  Plus,
  X,
  Lock,
  Loader2,
  KeyRound,
  Copy,
  Check,
  RotateCcw,
  Star,
  LifeBuoy,
  XCircle,
  Target,
  Users,
  Briefcase,
  Tag,
  Download,
  ChevronDown,
} from "lucide-react";
import {
  apiFetch,
  downloadAuthenticatedFile,
  getErrorMessage,
} from "../api/client";
import { fetchCategories, fetchProducts } from "../api/catalog";
import {
  fetchMyPaymentSummaries,
  initiateRazorpayPayment,
  openRazorpayCheckout,
  verifyRazorpayPayment,
  type PaymentSummaryDto,
} from "../api/payments";
import PaymentStatusBadge from "../components/customer/PaymentStatusBadge";
import { useStompTopic } from "../hooks/useStompTopic";
import { useToast } from "../components/Toast";
import type {
  CatalogProductCard,
  CategoryDepartment,
} from "../types/catalog";
import type {
  AddressLabel,
  BillPreview,
  CartItem,
  CartQuote,
  Coupon,
  CustomerAddress,
  NearestStoreResponse,
  Order,
  OrderStatus,
  PaymentMethod,
  RiderLocationEvent,
  StoreCatalogItem,
} from "../types/flyck";

type ViewMode =
  | { kind: "HOME" }
  | { kind: "BROWSE"; categorySlug: string; subSlug?: string; query?: string; brand?: string }
  | { kind: "ORDERS" };

const PROGRESS_STEPS: {
  key: string;
  label: string;
  statuses: OrderStatus[];
}[] = [
  { key: "PLACED", label: "Placed", statuses: ["PAYMENT_PENDING", "PLACED"] },
  { key: "PICKING", label: "Packing", statuses: ["PICKING", "PACKED"] },
  { key: "DELIVERY", label: "On the way", statuses: ["OUT_FOR_DELIVERY"] },
  { key: "DONE", label: "Delivered", statuses: ["DELIVERED"] },
];

const ORDER_STATUS_COPY: Partial<Record<OrderStatus, string>> = {
  PAYMENT_PENDING: "Waiting for payment",
  PLACED: "Order placed",
  PICKING: "Being packed",
  PACKED: "Packed, waiting for a rider",
  OUT_FOR_DELIVERY: "On the way",
  DELIVERED: "Delivered",
  CANCELLED: "Cancelled",
};

const TIP_OPTIONS = [0, 10, 20, 30, 50];

function isDesktopViewport(): boolean {
  return typeof window !== "undefined" && window.matchMedia("(min-width: 768px)").matches;
}
const INSTRUCTION_PRESETS = [
  "Leave at door",
  "Don't ring bell",
  "Call on arrival",
];

function getStepIndex(status: OrderStatus): number {
  const idx = PROGRESS_STEPS.findIndex((s) => s.statuses.includes(status));
  return idx === -1 ? 0 : idx;
}

export default function CustomerPage({
  onOpenCockpit,
}: {
  onOpenCockpit: () => void;
}) {
  const { showToast } = useToast();
  const [view, setViewState] = useState<ViewMode>({ kind: "HOME" });
  const [navDirection, setNavDirection] = useState<"forward" | "backward">("forward");
  const setView = useCallback((next: ViewMode) => {
    const rank = (k: ViewMode["kind"]) => (k === "HOME" ? 0 : k === "BROWSE" ? 1 : 2);
    setViewState((prev) => {
      setNavDirection(rank(next.kind) >= rank(prev.kind) ? "forward" : "backward");
      return next;
    });
  }, []);
  const [coords, setCoords] = useState({ lat: 21.201, lng: 81.355 });
  const [addresses, setAddresses] = useState<CustomerAddress[]>([]);
  const [selectedAddressId, setSelectedAddressId] = useState<number | null>(null);
  const [showAddressForm, setShowAddressForm] = useState(false);
  const [newAddr, setNewAddr] = useState({
    label: "HOME" as AddressLabel,
    flatOrHouse: "",
    streetArea: "",
    landmark: "",
  });

  const [storeInfo, setStoreInfo] = useState<NearestStoreResponse | null>(null);
  const [departments, setDepartments] = useState<CategoryDepartment[]>([]);
  const [shelves, setShelves] = useState<
    Array<{ key: string; title: string; subtitle: string; categorySlug: string; items: CatalogProductCard[] }>
  >([]);
  const [legacyCatalog, setLegacyCatalog] = useState<StoreCatalogItem[]>([]);

  const [cart, setCart] = useState<CartItem[]>([]);
  const [bill, setBill] = useState<BillPreview | null>(null);
  const [lockedQuote, setLockedQuote] = useState<CartQuote | null>(null);
  const [coupons, setCoupons] = useState<Coupon[]>([]);
  const [couponInput, setCouponInput] = useState("");
  const [appliedCouponCode, setAppliedCouponCode] = useState("");
  const [riderTip, setRiderTip] = useState(0);
  const [deliveryInstructions, setDeliveryInstructions] = useState("");
  const [address, setAddress] = useState("Set delivery location");
  const [paymentMethod, setPaymentMethod] = useState<PaymentMethod>("ONLINE");
  const [paymentSummaries, setPaymentSummaries] = useState<Record<string, PaymentSummaryDto>>({});
  const [pendingRetryOrderRef, setPendingRetryOrderRef] = useState<string | null>(null);
  const [demoPaymentsEnabled, setDemoPaymentsEnabled] = useState(false);
  const checkoutAttemptRef = useRef<{ quoteId: string; key: string } | null>(null);

  const [orders, setOrders] = useState<Order[]>([]);
  const [liveRiderPing, setLiveRiderPing] = useState<RiderLocationEvent | null>(null);
  const [copiedOtp, setCopiedOtp] = useState(false);
  const [expandedOrderRef, setExpandedOrderRef] = useState<string | null>(null);

  const [searchOpen, setSearchOpen] = useState(false);
  const [cartOpen, setCartOpen] = useState(false);
  const [pinPickerOpen, setPinPickerOpen] = useState(false);
  const [aiModalTab, setAiModalTab] = useState<"DISH" | "GOAL" | null>(null);
  const [sharedCartOpen, setSharedCartOpen] = useState(false);
  const [supportOrder, setSupportOrder] = useState<Order | null>(null);
  const [supportOpen, setSupportOpen] = useState(false);
  const [detailSlug, setDetailSlug] = useState<string | null>(null);
  const [detailOriginRect, setDetailOriginRect] = useState<DOMRect | null>(null);
  const [inventoryTick, setInventoryTick] = useState(0);

  const openProductDetail = useCallback((slugOrSku: string, rect?: DOMRect | null) => {
    setDetailOriginRect(rect ?? null);
    setDetailSlug(slugOrSku);
  }, []);

  const [error, setError] = useState("");
  const [isInitialLoading, setIsInitialLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [skuMeta, setSkuMeta] = useState<
    Record<
      string,
      {
        name: string;
        sellingPrice: number;
        availableStock: number;
        imageKey?: string | null;
        imageUrl?: string | null;
        categorySlug?: string | null;
        packSizeDisplay?: string | null;
      }
    >
  >({});

  // Global Cmd/Ctrl + K search shortcut
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setSearchOpen((prev) => !prev);
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, []);

  const activeOrder = orders.find(
    (o) => !["DELIVERED", "CANCELLED"].includes(o.status),
  );
  const currentLiveRiderPing =
    activeOrder && liveRiderPing?.orderReference === activeOrder.orderReference
      ? liveRiderPing
      : null;

  const fetchBillPreview = useCallback(async (code: string, tip: number) => {
    const params = new URLSearchParams();
    if (code.trim()) params.set("couponCode", code.trim());
    if (tip > 0) params.set("riderTip", String(tip));
    const qs = params.toString();
    const preview = await apiFetch<BillPreview>(
      `/cart/bill-preview${qs ? `?${qs}` : ""}`,
    );
    setBill(preview);
  }, []);

  const loadStoreShelves = useCallback(async (storeId: number) => {
    const [cats, produce, protein, under99, snacks, dairy, household] =
      await Promise.all([
        fetchCategories(storeId),
        fetchProducts({ storeId, category: "vegetables-and-fruits", size: 12, inStock: true }),
        fetchProducts({ storeId, highProtein: true, sort: "protein_per_rupee", size: 12, inStock: true }),
        fetchProducts({ storeId, priceMax: 99, sort: "discount_desc", size: 12, inStock: true }),
        fetchProducts({ storeId, category: "munchies-and-chips", size: 12, inStock: true }),
        fetchProducts({ storeId, category: "dairy-bread-and-eggs", size: 12, inStock: true }),
        fetchProducts({ storeId, category: "cleaning-essentials", size: 12, inStock: true }),
      ]);

    const allCards = [
      ...produce.content,
      ...protein.content,
      ...under99.content,
      ...snacks.content,
      ...dairy.content,
      ...household.content,
    ];
    const nextMeta: Record<
      string,
      {
        name: string;
        sellingPrice: number;
        availableStock: number;
        imageKey?: string | null;
        imageUrl?: string | null;
        categorySlug?: string | null;
        packSizeDisplay?: string | null;
      }
    > = {};
    allCards.forEach((p) => {
      nextMeta[p.sku] = {
        name: p.name,
        sellingPrice: Number(p.sellingPrice),
        availableStock: p.availableStock,
        imageKey: p.imageKey,
        imageUrl: p.imageUrl,
        categorySlug: p.categorySlug,
        packSizeDisplay: p.packSizeDisplay ?? p.unit,
      };
      // Also index every pack-size variant so switched SKUs resolve instantly before server echo
      p.variants?.forEach((v) => {
        nextMeta[v.sku] = {
          name: p.name,
          sellingPrice: Number(v.sellingPrice),
          availableStock: v.availableStock,
          imageKey: p.imageKey,
          imageUrl: p.imageUrl,
          categorySlug: p.categorySlug,
          packSizeDisplay: v.unit,
        };
      });
    });
    setSkuMeta((prev) => ({ ...prev, ...nextMeta }));

    setDepartments(cats);
    setShelves([
      {
        key: "fresh",
        title: "Fresh Harvest",
        subtitle: "Farm-picked produce for today",
        categorySlug: "vegetables-and-fruits",
        items: produce.content,
      },
      {
        key: "protein",
        title: "High-Protein Staples",
        subtitle: "Ranked by protein per rupee",
        categorySlug: "organic-and-healthy-living",
        items: protein.content,
      },
      {
        key: "under99",
        title: "Under ₹99",
        subtitle: "Everyday picks with sharp value",
        categorySlug: "ALL",
        items: under99.content,
      },
      {
        key: "dairy",
        title: "Dairy & Breakfast",
        subtitle: "Morning staples, chilled & ready",
        categorySlug: "dairy-bread-and-eggs",
        items: dairy.content,
      },
      {
        key: "snacks",
        title: "Late-Night Cravings",
        subtitle: "Chips, namkeen & quick bites",
        categorySlug: "munchies-and-chips",
        items: snacks.content,
      },
      {
        key: "home",
        title: "Household Refills",
        subtitle: "Laundry, dishwash & home care",
        categorySlug: "cleaning-essentials",
        items: household.content,
      },
    ]);
  }, []);

  const refreshAll = useCallback(async () => {
    try {
      const [nearest, cartData, orderData, savedAddrs, activeCoupons] =
        await Promise.all([
          apiFetch<NearestStoreResponse>(
            `/stores/nearest?lat=${coords.lat}&lng=${coords.lng}`,
          ),
          apiFetch<CartItem[]>("/cart"),
          apiFetch<Order[]>("/orders"),
          apiFetch<CustomerAddress[]>("/addresses").catch(() => []),
          apiFetch<Coupon[]>("/coupons").catch(() => []),
        ]);
      setError("");
      setStoreInfo(nearest);
      setAddress((prev) => {
        if (prev && prev !== "Set delivery location") return prev;
        const defaultAddr = savedAddrs.find((a) => a.isDefault) ?? savedAddrs[0];
        if (defaultAddr) {
          return `${defaultAddr.flatOrHouse}, ${defaultAddr.streetArea}`;
        }
        return nearest.store.area || nearest.store.name || "Set delivery location";
      });
      setCart(cartData);
      setOrders(orderData);
      setAddresses(savedAddrs);
      setCoupons(activeCoupons);
      await Promise.all([
        loadStoreShelves(nearest.store.id),
        fetchBillPreview(appliedCouponCode, riderTip),
      ]);
      apiFetch<{ demoPaymentsEnabled?: boolean }>("/health")
        .then((h) => setDemoPaymentsEnabled(h?.demoPaymentsEnabled === true))
        .catch(() => setDemoPaymentsEnabled(false));
      // Lightweight legacy lookup for shared-cart quick adds
      apiFetch<StoreCatalogItem[]>(`/stores/${nearest.store.id}/catalog`)
        .then((items) => {
          const legacyMeta: Record<string, { name: string; sellingPrice: number; availableStock: number }> = {};
          items.slice(0, 40).forEach((i) => {
            legacyMeta[i.sku] = {
              name: i.name,
              sellingPrice: Number(i.sellingPrice),
              availableStock: i.availableStock,
            };
          });
          setSkuMeta((prev) => ({ ...legacyMeta, ...prev }));
          setLegacyCatalog(items.slice(0, 24));
        })
        .catch(() => setLegacyCatalog([]));
    } catch (err: unknown) {
      setError(getErrorMessage(err));
      setStoreInfo(null);
    } finally {
      setIsInitialLoading(false);
    }
  }, [coords.lat, coords.lng, appliedCouponCode, riderTip, loadStoreShelves, fetchBillPreview]);

  useEffect(() => {
    const timer = window.setTimeout(() => {
      void refreshAll();
    }, 0);
    return () => window.clearTimeout(timer);
  }, [refreshAll]);

  useStompTopic<unknown>(
    activeOrder ? `/topic/orders/${activeOrder.orderReference}` : null,
    () => void refreshAll(),
  );

  useStompTopic<RiderLocationEvent>(
    activeOrder ? `/topic/orders/${activeOrder.orderReference}/location` : null,
    (ping) => setLiveRiderPing(ping),
  );

  // Live restock / PO / GRN updates for this dark store: re-fetch shelves + browse grids so
  // out-of-stock "Restocking" cards flip back to "+ Add" without a manual reload.
  useStompTopic<unknown>(
    storeInfo ? `/topic/stores/${storeInfo.store.id}/inventory` : null,
    () => {
      setInventoryTick((t) => t + 1);
      void refreshAll();
    },
  );

  const getCartQty = useCallback(
    (sku: string) => cart.find((c) => c.sku === sku)?.quantity ?? 0,
    [cart],
  );

  const totalUnits = cart.reduce((sum, item) => sum + item.quantity, 0);
  const grandTotal = lockedQuote
    ? Number(lockedQuote.grandTotal)
    : bill
      ? Number(bill.grandTotal)
      : 0;

  const updateCartRef = useRef<
    (sku: string, quantity: number, productName?: string, batchId?: number, restoreIndex?: number) => Promise<void>
  >(async () => {});

  const updateCart = useCallback(
    async (
      sku: string,
      quantity: number,
      productName?: string,
      batchId?: number,
      restoreIndex?: number,
    ) => {
      if (!storeInfo) return;
      const nextQty = Math.max(0, quantity);
      const removedIndex = cart.findIndex((c) => c.sku === sku);
      const prevItem = removedIndex >= 0 ? cart[removedIndex] : null;
      const prevQty = prevItem?.quantity ?? 0;

      // Interruptible optimistic update so rapid +/- taps never drop or stall
      setCart((prev) => {
        if (nextQty === 0) {
          return prev.filter((c) => c.sku !== sku);
        }
        const existingIdx = prev.findIndex((c) => c.sku === sku);
        if (existingIdx >= 0) {
          const copy = [...prev];
          copy[existingIdx] = { ...copy[existingIdx], quantity: nextQty };
          return copy;
        }
        const meta = skuMeta[sku];
        const inserted: CartItem = {
          id: Date.now(),
          userId: prevItem?.userId ?? 0,
          storeId: storeInfo.store.id,
          sku,
          quantity: nextQty,
          batchId: batchId ?? null,
          freshnessTag: prevItem?.freshnessTag ?? null,
          updatedAt: new Date().toISOString(),
          productName: prevItem?.productName ?? productName ?? meta?.name ?? null,
          packSizeDisplay: prevItem?.packSizeDisplay ?? meta?.packSizeDisplay ?? null,
          unitPrice: prevItem?.unitPrice ?? meta?.sellingPrice ?? null,
          imageKey: prevItem?.imageKey ?? meta?.imageKey ?? null,
          imageUrl: prevItem?.imageUrl ?? meta?.imageUrl ?? null,
          categorySlug: prevItem?.categorySlug ?? meta?.categorySlug ?? null,
        };
        if (restoreIndex !== undefined && restoreIndex >= 0 && restoreIndex <= prev.length) {
          const copy = [...prev];
          copy.splice(restoreIndex, 0, inserted);
          return copy;
        }
        return [...prev, inserted];
      });

      try {
        const updated = await apiFetch<CartItem[]>("/cart/items", {
          method: "POST",
          body: JSON.stringify({
            storeId: storeInfo.store.id,
            sku,
            quantity: nextQty,
            batchId: batchId ?? null,
          }),
        });
        // Preserve exact restore order locally when undoing
        setCart((prev) => {
          if (restoreIndex !== undefined && prev.some((p) => p.sku === sku)) {
            const ordered: CartItem[] = [];
            const serverMap = new Map(updated.map((u) => [u.sku, u]));
            prev.forEach((p) => {
              const s = serverMap.get(p.sku);
              if (s) {
                ordered.push(s);
                serverMap.delete(p.sku);
              }
            });
            serverMap.forEach((v) => ordered.push(v));
            return ordered;
          }
          return updated;
        });
        setLockedQuote(null);
        await fetchBillPreview(appliedCouponCode, riderTip);
        if (prevQty === 0 && nextQty === 1 && productName) {
          showToast(`Added ${productName}`);
        } else if (prevQty > 0 && nextQty === 0 && prevItem) {
          const itemLabel = prevItem.productName ?? skuMeta[sku]?.name ?? productName ?? sku;
          showToast(`Removed ${itemLabel}`, "info", {
            actionLabel: "Undo",
            onAction: () => {
              void updateCartRef.current(
                sku,
                prevQty,
                itemLabel,
                prevItem.batchId ?? undefined,
                removedIndex,
              );
            },
          });
        }
      } catch (err: unknown) {
        setError(getErrorMessage(err));
        showToast(getErrorMessage(err), "error");
        void refreshAll();
      }
    },
    [storeInfo, cart, skuMeta, appliedCouponCode, riderTip, fetchBillPreview, showToast, refreshAll],
  );

  useEffect(() => {
    updateCartRef.current = updateCart;
  }, [updateCart]);

  const handleClearCart = useCallback(async () => {
    try {
      await apiFetch("/cart", { method: "DELETE" });
      setCart([]);
      setLockedQuote(null);
      await fetchBillPreview(appliedCouponCode, riderTip);
      showToast("Basket cleared", "info");
    } catch (err: unknown) {
      showToast(getErrorMessage(err), "error");
    }
  }, [appliedCouponCode, riderTip, fetchBillPreview, showToast]);

  const cartListRef = useFlipList<HTMLDivElement>(cart.map((c) => `${c.sku}:${c.quantity}`).join("|"));

  const handleBatchAddMultiple = async (
    items: Array<{ sku: string; quantity: number; name: string }>,
  ) => {
    if (!storeInfo) return;
    for (const item of items) {
      const existing = cart.find((c) => c.sku === item.sku)?.quantity ?? 0;
      await apiFetch<CartItem[]>("/cart/items", {
        method: "POST",
        body: JSON.stringify({
          storeId: storeInfo.store.id,
          sku: item.sku,
          quantity: existing + item.quantity,
        }),
      });
    }
    setLockedQuote(null);
    await refreshAll();
  };

  const handleLockQuote = async (): Promise<CartQuote> => {
    const params = new URLSearchParams();
    const effectiveCode = bill?.appliedCoupon || appliedCouponCode;
    if (effectiveCode) params.set("couponCode", effectiveCode);
    if (riderTip > 0) params.set("riderTip", String(riderTip));
    const q = await apiFetch<CartQuote>(
      `/cart/quote${params.toString() ? `?${params.toString()}` : ""}`,
      { method: "POST" },
    );
    setLockedQuote(q);
    return q;
  };

  const handleCheckout = async () => {
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      const quote = lockedQuote ?? (await handleLockQuote());
      // Reuse one Idempotency-Key for retries of the same locked quote so a lost
      // response cannot create a duplicate order; reset once checkout succeeds.
      if (checkoutAttemptRef.current?.quoteId !== quote.quoteId) {
        checkoutAttemptRef.current = {
          quoteId: quote.quoteId,
          key: crypto.randomUUID?.() ?? `chk-${Date.now()}-${Math.random()}`,
        };
      }
      const idempKey = checkoutAttemptRef.current.key;
      const created = await apiFetch<Order>("/orders/checkout", {
        method: "POST",
        headers: { "Idempotency-Key": idempKey },
        body: JSON.stringify({
          deliveryAddress: address,
          deliveryLat: coords.lat,
          deliveryLng: coords.lng,
          paymentMethod,
          couponCode: quote.appliedCoupon ?? null,
          riderTip,
          deliveryInstructions: deliveryInstructions.trim() || null,
          quoteId: quote.quoteId,
        }),
      });
      setCartOpen(false);
      checkoutAttemptRef.current = null;
      setLockedQuote(null);
      setAppliedCouponCode("");
      setCouponInput("");
      setRiderTip(0);
      setView({ kind: "ORDERS" });

      if (paymentMethod === "ONLINE" && created.status === "PAYMENT_PENDING") {
        await launchRazorpayFlow(created.orderReference);
      } else {
        showToast(
          created.status === "PLACED"
            ? `Order ${created.orderReference} placed`
            : `Order ${created.orderReference} created — complete payment`,
        );
      }
      await refreshAll();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const launchRazorpayFlow = async (orderRef: string) => {
    try {
      const init = await initiateRazorpayPayment(orderRef);
      await openRazorpayCheckout(init, {
        onSuccess: async (resp) => {
          try {
            await verifyRazorpayPayment({
              orderReference: orderRef,
              razorpayOrderId: resp.razorpay_order_id,
              razorpayPaymentId: resp.razorpay_payment_id,
              razorpaySignature: resp.razorpay_signature,
            });
            setPendingRetryOrderRef(null);
            showToast(`Payment verified — ${orderRef} placed`);
            await refreshAll();
          } catch (vErr: unknown) {
            setPendingRetryOrderRef(orderRef);
            setError(getErrorMessage(vErr));
          }
        },
        onDismiss: () => {
          setPendingRetryOrderRef(orderRef);
          showToast("Payment cancelled — retry or switch to COD in Orders");
        },
        onFailure: (msg) => {
          setPendingRetryOrderRef(orderRef);
          setError(msg);
        },
      });
      fetchMyPaymentSummaries()
        .then((list) => {
          const map: Record<string, PaymentSummaryDto> = {};
          list.forEach((s) => {
            map[s.orderReference] = s;
          });
          setPaymentSummaries(map);
        })
        .catch(() => {});
    } catch (err: unknown) {
      setPendingRetryOrderRef(orderRef);
      setError(`${getErrorMessage(err)} — You can retry payment or switch to Cash on Delivery (COD).`);
    }
  };

  const simulatePaymentWebhook = async (
    orderReference: string,
    status: "SUCCESS" | "FAILED",
  ) => {
    if (busy || demoPaymentsEnabled !== true) return;
    setBusy(true);
    try {
      await apiFetch<Order>(
        `/orders/${orderReference}/simulate-payment?status=${status}`,
        { method: "POST" },
      );
      showToast(
        status === "SUCCESS"
          ? "Payment confirmed"
          : "Payment failed — stock released",
        status === "SUCCESS" ? "success" : "error",
      );
      await refreshAll();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleSwitchToCod = async (orderRef: string) => {
    if (busy) return;
    setBusy(true);
    setError("");
    try {
      await apiFetch<Order>(`/orders/${orderRef}/switch-to-cod`, {
        method: "POST",
      });
      setPendingRetryOrderRef(null);
      showToast(`Switched ${orderRef} to Cash on Delivery`, "success");
      await refreshAll();
    } catch (err: unknown) {
      const message = getErrorMessage(err);
      await refreshAll().catch(() => {});
      setError(message);
      showToast(message, "error");
    } finally {
      setBusy(false);
    }
  };

  const handleDownloadInvoice = async (orderRef: string) => {
    try {
      await downloadAuthenticatedFile(
        `/orders/${orderRef}/invoice.pdf`,
        `flyck-invoice-${orderRef}.pdf`,
      );
      showToast(`Invoice downloaded for ${orderRef}`, "success");
    } catch (err: unknown) {
      const message = getErrorMessage(err);
      setError(message);
      showToast(message, "error");
    }
  };

  const handleCancelOrder = async (orderRef: string) => {
    setBusy(true);
    try {
      await apiFetch<Order>(`/orders/${orderRef}/cancel`, { method: "POST" });
      showToast(`Cancelled ${orderRef}`, "info");
      await refreshAll();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleRateOrder = async (orderRef: string, rating: number) => {
    try {
      await apiFetch<Order>(`/orders/${orderRef}/rate?rating=${rating}`, {
        method: "POST",
      });
      showToast(`Rated ${orderRef} ${rating}/5`);
      await refreshAll();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  };

  const handleReorder = async (order: Order) => {
    if (!storeInfo) return;
    setBusy(true);
    try {
      for (const item of order.items) {
        await apiFetch<CartItem[]>("/cart/items", {
          method: "POST",
          body: JSON.stringify({
            storeId: storeInfo.store.id,
            sku: item.sku,
            quantity: item.quantity,
          }),
        });
      }
      setCartOpen(true);
      await refreshAll();
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setBusy(false);
    }
  };

  const handleSaveAddress = async (e: React.FormEvent) => {
    e.preventDefault();
    try {
      const saved = await apiFetch<CustomerAddress>("/addresses", {
        method: "POST",
        body: JSON.stringify({
          ...newAddr,
          latitude: coords.lat,
          longitude: coords.lng,
          isDefault: true,
        }),
      });
      setAddresses((prev) => [saved, ...prev]);
      setSelectedAddressId(saved.id);
      setAddress(`${saved.flatOrHouse}, ${saved.streetArea}`);
      setShowAddressForm(false);
      setNewAddr({ label: "HOME", flatOrHouse: "", streetArea: "", landmark: "" });
      showToast(`Saved ${saved.label} address`);
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    }
  };

  const activeStoreLocation = useMemo(() => {
    const s = storeInfo?.store;
    return s ? { lat: s.latitude, lng: s.longitude } : null;
  }, [storeInfo]);

  const activeCustomerLocation = useMemo(() => {
    if (activeOrder) {
      return { lat: activeOrder.deliveryLat, lng: activeOrder.deliveryLng };
    }
    return coords;
  }, [activeOrder, coords]);

  return (
    <div className="min-h-[100dvh] pb-[calc(6rem+env(safe-area-inset-bottom))] md:pb-12">
      <Navbar
        onOpenCockpit={onOpenCockpit}
        onOpenSearch={() => setSearchOpen(true)}
        onOpenPinPicker={() => setPinPickerOpen(true)}
        onOpenAiChef={() => setAiModalTab("DISH")}
        onOpenGoalPlan={() => setAiModalTab("GOAL")}
        onOpenSharedCart={() => setSharedCartOpen(true)}
        onOpenCart={() => setCartOpen(true)}
        onOpenSupport={() => {
          setSupportOrder(null);
          setSupportOpen(true);
        }}
        onGoHome={() => setView({ kind: "HOME" })}
        deliveryEtaMinutes={storeInfo?.estimatedDeliveryMinutes}
        storeArea={storeInfo?.store.area}
        cartCount={totalUnits}
      />

      {error && (
        <div className="max-w-[1440px] mx-auto px-3 sm:px-6 pt-3">
          <div
            role="alert"
            className="p-3 rounded-[14px] bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] text-xs font-medium flex items-center justify-between gap-2"
          >
            <span>{error}</span>
            <button
              type="button"
              onClick={() => setError("")}
              className="font-semibold underline cursor-pointer"
            >
              Dismiss
            </button>
          </div>
        </div>
      )}

      {/* VIEW: HOME STOREFRONT */}
      {view.kind === "HOME" && (
        <main className="max-w-[1440px] mx-auto px-3 sm:px-6 py-4 sm:py-6 space-y-8 sm:space-y-10">
          {/* Calm Apple Editorial Hero */}
          <section className="apple-card rounded-[24px] p-5 sm:p-10 bg-[var(--flyck-studio)] flex flex-col md:flex-row md:items-end justify-between gap-5 sm:gap-6">
            <div className="max-w-xl space-y-3">
              <div className="num-slashed inline-flex items-center gap-1.5 text-xs font-semibold text-[var(--flyck-accent-text)]">
                <MapPin className="w-3.5 h-3.5" />
                {isInitialLoading
                  ? "Checking nearest dark store..."
                  : storeInfo
                    ? `${storeInfo.estimatedDeliveryMinutes} min delivery • ${storeInfo.store.name}`
                    : "Outside delivery zone"}
              </div>
              <h1 className="font-display text-[28px] leading-tight sm:text-5xl font-bold text-balance text-[var(--flyck-text)]">
                Fresh essentials. At your door in minutes.
              </h1>
              <p className="text-sm sm:text-base text-[var(--flyck-text-secondary)]">
                Upfront prices, fresh-pack dates, and live order tracking.
              </p>
            </div>

            <div className="flex flex-wrap gap-2.5 shrink-0">
              <button
                type="button"
                onClick={() =>
                  setView({ kind: "BROWSE", categorySlug: "ALL" })
                }
                className="btn-tactile min-h-[44px] px-5 rounded-full apple-btn-primary text-sm font-semibold cursor-pointer whitespace-nowrap"
              >
                Shop essentials
              </button>
              <button
                type="button"
                onClick={() => setAiModalTab("DISH")}
                className="btn-tactile min-h-[44px] px-5 rounded-full border border-[var(--flyck-border-strong)] bg-[var(--flyck-surface)] text-[var(--flyck-text)] text-sm font-semibold cursor-pointer"
              >
                Plan a dish
              </button>
            </div>
          </section>

          {/* Compact Active Order Strip if in flight */}
          {activeOrder && (
            <button
              type="button"
              onClick={() => setView({ kind: "ORDERS" })}
              className="w-full apple-card rounded-[16px] px-4 py-3 flex items-center justify-between gap-3 hover:border-[var(--flyck-border-strong)] cursor-pointer text-left"
            >
              <div className="min-w-0">
                <div className="text-xs font-semibold text-[var(--flyck-accent-text)]">
                  Active order • {activeOrder.status.replaceAll("_", " ")}
                </div>
                <div className="text-sm font-semibold text-[var(--flyck-text)] num-slashed truncate">
                  {activeOrder.orderReference} • ₹{activeOrder.totalAmount}
                </div>
              </div>
              <span className="inline-flex items-center gap-1 text-xs font-semibold text-[var(--flyck-text-secondary)] shrink-0">
                Track <ChevronRight className="w-4 h-4" />
              </span>
            </button>
          )}

          {/* 20-Department Studio Grid */}
          {isInitialLoading && departments.length === 0 ? (
            <section className="space-y-4" aria-busy="true">
              <div className="space-y-2">
                <div className="flyck-skeleton h-7 w-48 rounded-[8px]" />
                <div className="flyck-skeleton h-3 w-36 rounded-full" />
              </div>
              <div className="grid grid-cols-4 sm:grid-cols-5 lg:grid-cols-10 gap-3">
                {Array.from({ length: 10 }).map((_, idx) => (
                  <div key={idx} className="space-y-2">
                    <div className="flyck-skeleton w-full aspect-square rounded-[8px]" />
                    <div className="flyck-skeleton h-3 w-3/4 mx-auto rounded-full" />
                  </div>
                ))}
              </div>
            </section>
          ) : departments.length > 0 && (
            <section className="space-y-4">
              <div className="flex items-end justify-between gap-2">
                <div>
                  <h2 className="font-display text-xl sm:text-2xl font-bold text-[var(--flyck-text)]">
                    Shop by department
                  </h2>
                  <p className="num-slashed mt-1.5 text-xs text-[var(--flyck-text-secondary)]">
                    {departments.length} departments across {departments.reduce((s, d) => s + d.skuCount, 0).toLocaleString()} SKUs
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => setView({ kind: "BROWSE", categorySlug: "ALL" })}
                  className="-my-2 px-2 py-2 text-xs font-semibold text-[var(--flyck-accent-text)] cursor-pointer whitespace-nowrap"
                >
                  Browse all
                </button>
              </div>

              <div className="grid grid-cols-4 sm:grid-cols-5 lg:grid-cols-10 items-start gap-x-2 gap-y-4 sm:gap-x-3">
                {departments.slice(0, 20).map((dept) => {
                  const DeptIcon = iconFor(dept.slug, dept.name);
                  return (
                    <button
                      key={dept.slug}
                      type="button"
                      onClick={() =>
                        setView({ kind: "BROWSE", categorySlug: dept.slug })
                      }
                      className="btn-tactile flex min-w-0 flex-col items-center gap-2 text-center cursor-pointer group"
                    >
                      <span
                        aria-hidden="true"
                        className={`mx-auto flex h-14 w-14 sm:h-16 sm:w-16 items-center justify-center rounded-full text-[var(--tint-ink)] transition group-hover:brightness-[0.97] ${tintClassFor(dept.slug)}`}
                      >
                        <DeptIcon className="h-6 w-6 sm:h-7 sm:w-7" strokeWidth={1.75} />
                      </span>
                      <span className="flex min-h-[2rem] items-center justify-center text-xs font-medium leading-tight text-[var(--flyck-text)] text-balance line-clamp-2">
                        {dept.name.split("&")[0].trim()}
                      </span>
                    </button>
                  );
                })}
              </div>
            </section>
          )}

          {/* Dual Feature Callout Tiles (Apple layout) */}
          <section className="grid md:grid-cols-2 gap-4">
            <button
              type="button"
              onClick={() => setAiModalTab("DISH")}
              className="apple-card rounded-[20px] p-6 text-left hover:border-[var(--flyck-border-strong)] transition-colors cursor-pointer space-y-2"
            >
              <Utensils className="w-5 h-5 text-[var(--flyck-accent-text)]" />
              <h3 className="font-display text-xl font-bold text-[var(--flyck-text)]">
                Dish-to-Cart AI
              </h3>
              <p className="text-sm text-[var(--flyck-text-secondary)]">
                Paste a recipe URL or type any dish. Pantry staples stay unchecked until you need them.
              </p>
              <span className="inline-flex items-center gap-1 text-xs font-semibold text-[var(--flyck-accent-text)] pt-1">
                Open planner <ChevronRight className="w-3.5 h-3.5" />
              </span>
            </button>

            <button
              type="button"
              onClick={() => setAiModalTab("GOAL")}
              className="apple-card rounded-[20px] p-6 text-left hover:border-[var(--flyck-border-strong)] transition-colors cursor-pointer space-y-2"
            >
              <Target className="w-5 h-5 text-[var(--flyck-accent-text)]" />
              <h3 className="font-display text-xl font-bold text-[var(--flyck-text)]">
                Goal-to-Cart Optimizer
              </h3>
              <p className="text-sm text-[var(--flyck-text-secondary)]">
                Set daily protein targets and budget. Our knapsack solver picks optimal pack sizes.
              </p>
              <span className="inline-flex items-center gap-1 text-xs font-semibold text-[var(--flyck-accent-text)] pt-1">
                Build a plan <ChevronRight className="w-3.5 h-3.5" />
              </span>
            </button>
          </section>

          {/* Curated Horizontal Shelves */}
          {shelves.map(
            (shelf) =>
              shelf.items.length > 0 && (
                <section key={shelf.key} className="space-y-3">
                  <div className="flex items-end justify-between gap-2">
                    <div>
                      <h2 className="font-display text-xl font-bold text-[var(--flyck-text)]">
                        {shelf.title}
                      </h2>
                      <p className="text-xs text-[var(--flyck-text-secondary)]">
                        {shelf.subtitle}
                      </p>
                    </div>
                    <button
                      type="button"
                      onClick={() =>
                        setView({
                          kind: "BROWSE",
                          categorySlug: shelf.categorySlug,
                        })
                      }
                      className="text-xs font-semibold text-[var(--flyck-accent-text)] shrink-0 cursor-pointer"
                    >
                      See all →
                    </button>
                  </div>

                  <ShelfCarousel label={shelf.title}>
                    {shelf.items.map((item) => (
                      <ProductCard
                        key={item.sku}
                        product={item}
                        compact
                        getCartQty={getCartQty}
                        onUpdateCart={(sku, qty, name, batchId) =>
                          void updateCart(sku, qty, name, batchId)
                        }
                        onOpenDetail={openProductDetail}
                      />
                    ))}
                  </ShelfCarousel>
                </section>
              ),
          )}

          {/* Shared Cart & Saved Addresses Row */}
          <section className="grid md:grid-cols-2 gap-4">
            <button
              type="button"
              onClick={() => setSharedCartOpen(true)}
              className="apple-card rounded-[18px] p-5 flex items-center justify-between gap-4 text-left hover:border-[var(--flyck-border-strong)] cursor-pointer"
            >
              <div className="space-y-1">
                <div className="text-sm font-semibold text-[var(--flyck-text)] flex items-center gap-2">
                  <Users className="w-4 h-4 text-[var(--flyck-accent-text)]" />
                  Live Shared Cart & Split UPI
                </div>
                <p className="text-xs text-[var(--flyck-text-secondary)]">
                  Shop together in real time and settle individually via UPI links.
                </p>
              </div>
              <ChevronRight className="w-4 h-4 text-[var(--flyck-text-muted)] shrink-0" />
            </button>

            <div className="apple-card rounded-[18px] p-5 space-y-2.5">
              <div className="flex items-center justify-between">
                <span className="text-sm font-semibold text-[var(--flyck-text)]">
                  Saved Addresses
                </span>
                <button
                  type="button"
                  onClick={() => setShowAddressForm((s) => !s)}
                  className="text-xs font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                >
                  {showAddressForm ? "Close" : "+ Add"}
                </button>
              </div>
              {addresses.length > 0 && (
                <div className="flex flex-wrap gap-1.5">
                  {addresses.map((a) => {
                    const Icon = a.label === "WORK" ? Briefcase : Home;
                    const active = selectedAddressId === a.id;
                    return (
                      <button
                        key={a.id}
                        type="button"
                        onClick={() => {
                          setSelectedAddressId(a.id);
                          setCoords({ lat: a.latitude, lng: a.longitude });
                          setAddress(`${a.flatOrHouse}, ${a.streetArea}`);
                        }}
                        className={`inline-flex items-center gap-1 px-2.5 py-1 rounded-full text-xs border cursor-pointer ${
                          active
                            ? "border-[var(--accent-border-safe)] bg-[var(--flyck-accent-soft)] text-[var(--flyck-accent-text)] font-semibold"
                            : "border-[var(--flyck-border)] bg-[var(--flyck-studio)] text-[var(--flyck-text-secondary)]"
                        }`}
                      >
                        <Icon className="w-3 h-3" /> {a.label}
                      </button>
                    );
                  })}
                </div>
              )}
              {showAddressForm && (
                <form
                  onSubmit={(e) => void handleSaveAddress(e)}
                  className="grid sm:grid-cols-3 gap-2 pt-1"
                >
                  <input
                    required
                    placeholder="Flat / House"
                    value={newAddr.flatOrHouse}
                    onChange={(e) =>
                      setNewAddr({ ...newAddr, flatOrHouse: e.target.value })
                    }
                    className="input-field h-9 px-2.5 rounded-[10px] text-xs"
                  />
                  <input
                    required
                    placeholder="Street / Area"
                    value={newAddr.streetArea}
                    onChange={(e) =>
                      setNewAddr({ ...newAddr, streetArea: e.target.value })
                    }
                    className="input-field h-9 px-2.5 rounded-[10px] text-xs"
                  />
                  <button
                    type="submit"
                    className="h-9 rounded-full apple-btn-primary text-xs font-semibold cursor-pointer"
                  >
                    Save Pin
                  </button>
                </form>
              )}
            </div>
          </section>

          <Footer embedded />
        </main>
      )}

      {/* VIEW: BLINKIT-STYLE SPLIT CATEGORY BROWSER */}
      {view.kind === "BROWSE" && storeInfo && (
        <div
          key={`browse-${view.categorySlug}`}
          className={navDirection === "forward" ? "animate-slide-forward" : "animate-slide-backward"}
        >
        <CategoryBrowser
          key={`${view.categorySlug}|${view.subSlug ?? "ALL"}|${view.query ?? ""}|${view.brand ?? "ALL"}`}
          storeId={storeInfo.store.id}
          refreshToken={inventoryTick}
          departments={departments}
          initialCategorySlug={view.categorySlug}
          initialSubCategorySlug={view.subSlug}
          initialQuery={view.query}
          initialBrand={view.brand}
          getCartQty={getCartQty}
          onUpdateCart={(sku, qty, name, batchId) =>
            void updateCart(sku, qty, name, batchId)
          }
          onOpenDetail={openProductDetail}
          onBackHome={() => setView({ kind: "HOME" })}
        />
        </div>
      )}

      {/* VIEW: ORDERS & LIVE TRACKER */}
      {view.kind === "ORDERS" && (
        <main
          className={`max-w-4xl mx-auto px-4 sm:px-6 py-6 space-y-6 ${
            navDirection === "forward" ? "animate-slide-forward" : "animate-slide-backward"
          }`}
        >
          <div className="flex items-center justify-between gap-3">
            <h1 className="font-display text-2xl font-bold text-[var(--flyck-text)] text-balance">
              Your orders
            </h1>
            <Pressable
              onClick={() => setView({ kind: "HOME" })}
              className="min-h-[44px] shrink-0 whitespace-nowrap rounded-full px-3 text-sm font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
            >
              Back to shopping
            </Pressable>
          </div>

          {activeOrder && (
            <section className="rounded-[20px] bg-[var(--surface-2)] p-4 sm:p-5 space-y-4 shadow-[inset_0_1px_0_var(--border-subtle)]">
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div>
                  <div className="text-sm font-semibold text-[var(--flyck-accent-text)]">
                    {ORDER_STATUS_COPY[activeOrder.status] ?? activeOrder.status.replaceAll("_", " ").toLowerCase()}
                  </div>
                  <h2 className="num-slashed font-display text-xl font-bold text-[var(--flyck-text)]">
                    {activeOrder.orderReference}
                  </h2>
                  <p className="num-slashed text-sm text-[var(--flyck-text-secondary)] mt-1">
                    {activeOrder.items.length} {activeOrder.items.length === 1 ? "item" : "items"} •{" "}
                    <CountUp value={Number(activeOrder.totalAmount)} kind="inr" />
                  </p>
                </div>

                <div className="flex items-center gap-2">
                  {(activeOrder.status === "PAYMENT_PENDING" ||
                    activeOrder.status === "PLACED") && (
                    <HoldToConfirmButton
                      label="Hold to cancel"
                      holdingLabel="Keep holding…"
                      confirmedLabel="Cancelling"
                      disabled={busy}
                      icon={<XCircle className="w-3.5 h-3.5" />}
                      onConfirm={() =>
                        void handleCancelOrder(activeOrder.orderReference)
                      }
                      className="min-h-[44px] px-4"
                    />
                  )}
                  <Pressable
                    onClick={() => {
                      void navigator.clipboard?.writeText(activeOrder.deliveryOtp);
                      setCopiedOtp(true);
                      showToast("OTP copied", "info");
                      window.setTimeout(() => setCopiedOtp(false), 1600);
                    }}
                    aria-label={`Delivery code ${activeOrder.deliveryOtp}, tap to copy`}
                    className="num-slashed min-h-[44px] px-4 rounded-full bg-[var(--surface-3)] inline-flex items-center gap-2 text-sm font-bold text-[var(--ink-primary)] cursor-pointer"
                  >
                    <KeyRound className="w-3.5 h-3.5 text-[var(--ink-primary)]" />
                    Delivery code {activeOrder.deliveryOtp}
                    <MorphIcon
                      active={copiedOtp}
                      size={14}
                      iconA={<Copy className="w-3.5 h-3.5 text-[var(--ink-muted)]" />}
                      iconB={<Check className="w-3.5 h-3.5 text-[var(--status-success)]" />}
                    />
                  </Pressable>
                </div>
              </div>

              <ConnectedStepper
                steps={PROGRESS_STEPS.map((st) => ({ key: st.key, label: st.label }))}
                activeIndex={getStepIndex(activeOrder.status)}
                className="py-2"
              />

              {activeOrder.status === "PAYMENT_PENDING" &&
                demoPaymentsEnabled === true && (
                <div className="p-3.5 rounded-[14px] bg-[var(--flyck-warn-soft)] flex flex-wrap items-center justify-between gap-2 text-xs">
                  <span className="font-medium text-[var(--flyck-warn)]">
                    Demo payment: your items are held for 5 minutes
                  </span>
                  <div className="flex gap-2">
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() =>
                        void simulatePaymentWebhook(
                          activeOrder.orderReference,
                          "SUCCESS",
                        )
                      }
                      className="min-h-[44px] px-4 rounded-full apple-btn-primary text-sm font-semibold cursor-pointer"
                    >
                      Pay now
                    </button>
                    <button
                      type="button"
                      disabled={busy}
                      onClick={() =>
                        void simulatePaymentWebhook(
                          activeOrder.orderReference,
                          "FAILED",
                        )
                      }
                      className="min-h-[44px] px-4 rounded-full bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] text-sm font-semibold cursor-pointer"
                    >
                      Fail payment
                    </button>
                  </div>
                </div>
              )}

              {activeStoreLocation && storeInfo && (
                <ActiveOrderMapCard
                  orderReference={activeOrder.orderReference}
                  orderStatus={activeOrder.status}
                  storeName={storeInfo.store.name}
                  storeLocation={activeStoreLocation}
                  customerLocation={activeCustomerLocation}
                  liveRiderPing={currentLiveRiderPing}
                  fallbackDistanceKm={storeInfo.distanceKm}
                  fallbackEtaMinutes={storeInfo.estimatedDeliveryMinutes}
                />
              )}
            </section>
          )}

          {orders.length === 0 ? (
            <div className="rounded-[18px] bg-[var(--surface-2)] p-10 text-center text-sm text-[var(--flyck-text-secondary)]">
              No orders yet. Add a few essentials to your bag to place your first order.
            </div>
          ) : (
            <div className="space-y-3">
              <h2 className="text-sm font-semibold text-[var(--flyck-text-secondary)]">Order history</h2>
              {orders.map((o) => {
                const expanded = expandedOrderRef === o.orderReference;
                return (
                  <div
                    key={o.orderReference}
                    className="rounded-[16px] bg-[var(--surface-2)] p-4 space-y-3 text-sm"
                  >
                    <div className="flex items-start justify-between gap-3">
                      <div className="min-w-0 space-y-1">
                        <div className="num-slashed font-semibold text-[var(--flyck-text)]">
                          {o.orderReference}
                        </div>
                        <div className="text-xs text-[var(--flyck-text-secondary)]">
                          {ORDER_STATUS_COPY[o.status] ?? o.status.replaceAll("_", " ").toLowerCase()}
                        </div>
                      </div>
                      <div className="num-slashed shrink-0 text-base font-bold text-[var(--flyck-text)]">
                        {formatINR(Number(o.totalAmount))}
                      </div>
                    </div>

                    <div className="space-y-1.5 text-xs text-[var(--flyck-text-secondary)]">
                      <div className="num-slashed">
                        {o.paymentMethod === "COD" ? "Pay on delivery" : "Paid online"} • {o.paymentStatus.toLowerCase().replaceAll("_", " ")}
                        {Number(o.refundedAmount ?? 0) > 0 && (
                          <span className="ml-2 text-[var(--flyck-accent-text)] font-semibold">
                            Refunded {formatINR(Number(o.refundedAmount))}
                          </span>
                        )}
                      </div>
                      <PaymentStatusBadge
                        summary={paymentSummaries[o.orderReference]}
                        fallbackTxnId={o.paymentTransactionId}
                      />
                    </div>

                    {(o.status === "PAYMENT_PENDING" || pendingRetryOrderRef === o.orderReference) &&
                      o.paymentMethod === "ONLINE" && (
                        <div className="flex flex-wrap items-center gap-2">
                          <Pressable
                            onClick={() => void launchRazorpayFlow(o.orderReference)}
                            className="min-h-[44px] px-5 rounded-full apple-btn-primary text-sm font-semibold cursor-pointer"
                          >
                            Retry payment
                          </Pressable>
                          <Pressable
                            disabled={busy}
                            onClick={() => void handleSwitchToCod(o.orderReference)}
                            className="min-h-[44px] px-5 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] text-sm font-semibold cursor-pointer disabled:opacity-50"
                          >
                            Pay on delivery instead
                          </Pressable>
                        </div>
                      )}

                    <Pressable
                      onClick={() => setExpandedOrderRef(expanded ? null : o.orderReference)}
                      aria-expanded={expanded}
                      className="flex min-h-[44px] w-full items-center justify-between rounded-[12px] bg-[var(--surface-3)] px-3 text-sm font-medium cursor-pointer"
                    >
                      <span className="num-slashed">
                        {o.items.length} {o.items.length === 1 ? "item" : "items"}
                      </span>
                      <ChevronDown
                        className={`h-4 w-4 text-[var(--ink-muted)] transition-transform duration-200 ${expanded ? "rotate-180" : ""}`}
                      />
                    </Pressable>
                    <Collapse open={expanded}>
                      <ul className="space-y-2 pt-1">
                        {o.items.map((item) => (
                          <li key={item.sku} className="flex items-baseline justify-between gap-3 text-sm">
                            <span className="min-w-0 truncate">
                              <span className="num-slashed">{item.quantity}</span> × {item.productName}
                            </span>
                            <span className="num-slashed shrink-0 text-[var(--flyck-text-secondary)]">
                              {formatINR(Number(item.lineTotal))}
                            </span>
                          </li>
                        ))}
                      </ul>
                    </Collapse>

                    <div className="flex flex-wrap items-center gap-2">
                      <Pressable
                        onClick={() => void handleReorder(o)}
                        className="inline-flex min-h-[44px] items-center gap-1.5 rounded-full bg-[var(--surface-3)] px-4 text-sm font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                      >
                        <RotateCcw className="w-4 h-4" /> Reorder
                      </Pressable>
                      {o.status === "DELIVERED" && (
                        <>
                          <Pressable
                            onClick={() => void handleDownloadInvoice(o.orderReference)}
                            className="inline-flex min-h-[44px] items-center gap-1.5 rounded-full bg-[var(--surface-3)] px-4 text-sm font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                          >
                            <Download className="w-4 h-4" /> Invoice
                          </Pressable>
                          <Pressable
                            onClick={() => {
                              setSupportOrder(o);
                              setSupportOpen(true);
                            }}
                            className="inline-flex min-h-[44px] items-center gap-1.5 rounded-full bg-[var(--surface-3)] px-4 text-sm font-semibold text-[var(--flyck-text)] cursor-pointer"
                          >
                            <LifeBuoy className="w-4 h-4" /> Refund or help
                          </Pressable>
                          <div className="flex items-center" role="group" aria-label="Rate this order">
                            {[1, 2, 3, 4, 5].map((star) => (
                              <button
                                key={star}
                                type="button"
                                onClick={() => void handleRateOrder(o.orderReference, star)}
                                aria-label={`Rate ${star} ${star === 1 ? "star" : "stars"}`}
                                className="flex h-11 w-9 items-center justify-center cursor-pointer"
                              >
                                <Star
                                  className={`w-5 h-5 ${
                                    (o.rating ?? 0) >= star
                                      ? "fill-amber-400 text-amber-400"
                                      : "text-[var(--flyck-text-muted)]"
                                  }`}
                                />
                              </button>
                            ))}
                          </div>
                        </>
                      )}
                    </div>
                  </div>
                );
              })}
            </div>
          )}
        </main>
      )}

      {/* Floating bag pill (mobile thumb zone, above the tab bar) */}
      <AnimatePresence>
        {totalUnits > 0 && !cartOpen && (
          <motion.div
            key="bag-pill"
            className="md:hidden fixed bottom-[72px] inset-x-4 z-30"
            initial={{ opacity: 0, y: 16 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: 12, transition: { duration: dur.fast, ease: ease.out } }}
            transition={spring.smooth}
          >
            <Pressable
              onClick={() => setCartOpen(true)}
              aria-label={`View bag, ${totalUnits} ${totalUnits === 1 ? "item" : "items"}`}
              className="apple-btn-primary flex h-12 w-full cursor-pointer items-center justify-between rounded-full px-5 text-sm font-bold"
              style={{ boxShadow: "var(--shadow-popover)" }}
            >
              <span className="num-slashed">
                <CountUp value={totalUnits} /> {totalUnits === 1 ? "item" : "items"}
              </span>
              <span className="inline-flex items-center gap-2">
                <CountUp value={grandTotal} kind="inr" className="num-slashed" />
                <span>View bag</span>
              </span>
            </Pressable>
          </motion.div>
        )}
      </AnimatePresence>

      {/* Mobile Bottom Tab Bar */}
      <nav
        aria-label="Mobile navigation"
        className="md:hidden fixed bottom-0 inset-x-0 z-30 apple-glass-bar border-t h-16 px-2 grid grid-cols-5 items-center pb-[env(safe-area-inset-bottom)]"
      >
        {[
          {
            label: "Home",
            icon: Home,
            active: view.kind === "HOME",
            onClick: () => setView({ kind: "HOME" }),
          },
          {
            label: "Categories",
            icon: LayoutGrid,
            active: view.kind === "BROWSE",
            onClick: () => setView({ kind: "BROWSE", categorySlug: "ALL" }),
          },
          {
            label: "AI Chef",
            icon: Utensils,
            active: aiModalTab !== null,
            onClick: () => setAiModalTab("DISH"),
          },
          {
            label: "Cart",
            icon: ShoppingBag,
            active: cartOpen,
            badge: totalUnits > 0 ? totalUnits : undefined,
            onClick: () => setCartOpen(true),
          },
          {
            label: "Orders",
            icon: Clock,
            active: view.kind === "ORDERS",
            onClick: () => setView({ kind: "ORDERS" }),
          },
        ].map((tab) => {
          const Icon = tab.icon;
          return (
            <Pressable
              key={tab.label}
              onClick={tab.onClick}
              aria-current={tab.active ? "page" : undefined}
              className={`relative flex min-h-[48px] cursor-pointer flex-col items-center justify-center gap-0.5 rounded-[12px] transition-colors ${
                tab.active ? "text-[var(--brand-ink)]" : "text-[var(--ink-muted)]"
              }`}
            >
              {tab.active && (
                <motion.span
                  layoutId="mobile-tab-indicator"
                  aria-hidden="true"
                  transition={spring.snap}
                  className="absolute inset-x-2 top-0.5 h-8 rounded-full bg-[var(--brand-soft)]"
                />
              )}
              <Icon className="relative h-[18px] w-[18px]" />
              <span className="relative text-[11px] font-medium">{tab.label}</span>
              {tab.badge && (
                <span className="num-slashed absolute right-3 top-0 flex h-4 min-w-[16px] items-center justify-center rounded-full bg-[var(--accent)] px-1 text-[10px] font-bold text-[var(--accent-ink)]">
                  {tab.badge}
                </span>
              )}
            </Pressable>
          );
        })}
      </nav>

      {/* Bag drawer: side panel on desktop, bottom sheet on phones */}
      <AnimatePresence>
        {cartOpen && (
          <div
            key="bag"
            className="fixed inset-0 z-50 flex items-end md:items-stretch md:justify-end"
          >
            <motion.div
              className="absolute inset-0 bg-[var(--scrim)]"
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0 }}
              transition={{ duration: dur.panel, ease: ease.out }}
              onClick={() => setCartOpen(false)}
              aria-hidden="true"
            />
            <motion.aside
              role="dialog"
              aria-modal="true"
              aria-label="Your bag"
              initial={isDesktopViewport() ? { x: 48, opacity: 0 } : { y: 64, opacity: 0 }}
              animate={{ x: 0, y: 0, opacity: 1 }}
              exit={
                isDesktopViewport()
                  ? { x: 32, opacity: 0, transition: { duration: dur.base, ease: ease.out } }
                  : { y: 48, opacity: 0, transition: { duration: dur.base, ease: ease.out } }
              }
              transition={spring.smooth}
              style={{ boxShadow: "var(--rim), var(--shadow-overlay)" }}
              className="relative flex max-h-[92dvh] w-full flex-col overflow-hidden rounded-t-[28px] bg-[var(--surface-2)] md:max-h-full md:w-[440px] md:rounded-l-[28px] md:rounded-r-none"
            >
              <div className="flex h-16 shrink-0 items-center justify-between gap-2 px-5">
                <h2 className="font-display text-lg font-bold text-[var(--ink-primary)]">
                  Your bag
                  {totalUnits > 0 && (
                    <span className="ml-2 inline-flex h-6 min-w-6 items-center justify-center rounded-full bg-[var(--brand-soft)] px-2 align-middle text-xs font-semibold text-[var(--brand-ink)]">
                      <CountUp value={totalUnits} className="num-slashed" />
                    </span>
                  )}
                </h2>
                <div className="flex items-center gap-2">
                  {cart.length > 0 && (
                    <HoldToConfirmButton
                      label="Clear"
                      holdingLabel="Hold"
                      confirmedLabel="Cleared"
                      onConfirm={() => void handleClearCart()}
                      className="h-11 px-4"
                    />
                  )}
                  <Pressable
                    onClick={() => setCartOpen(false)}
                    aria-label="Close bag"
                    className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)]"
                  >
                    <X className="h-4 w-4" />
                  </Pressable>
                </div>
              </div>

              <ElasticScrollContainer axis="y" className="flex-1 space-y-5 overflow-y-auto px-4 pb-5 pt-1">
                {cart.length === 0 ? (
                  <div className="flex flex-col items-center gap-3 py-14 text-center">
                    <span className="flex h-14 w-14 items-center justify-center rounded-full bg-[var(--brand-soft)] text-[var(--brand-ink)]">
                      <ShoppingBag className="h-6 w-6" />
                    </span>
                    <div className="space-y-1">
                      <p className="text-base font-semibold text-[var(--ink-primary)]">Your bag is empty</p>
                      <p className="text-sm text-[var(--ink-secondary)]">Add a few essentials and they will show up here.</p>
                    </div>
                    <Pressable
                      onClick={() => setCartOpen(false)}
                      className="apple-btn-primary mt-1 h-11 cursor-pointer whitespace-nowrap rounded-full px-6 text-sm font-bold"
                    >
                      Keep shopping
                    </Pressable>
                  </div>
                ) : (
                  <>
                    <div ref={cartListRef} className="space-y-2">
                      {cart.map((c) => {
                        const meta = skuMeta[c.sku];
                        const displayName = c.productName ?? meta?.name ?? null;
                        const displayPack =
                          c.packSizeDisplay ?? c.unit ?? meta?.packSizeDisplay ?? null;
                        const resolvedPrice =
                          c.unitPrice != null
                            ? Number(c.unitPrice)
                            : meta?.sellingPrice != null
                              ? Number(meta.sellingPrice)
                              : null;
                        const imgKey = c.imageKey ?? meta?.imageKey;
                        const imgUrl = c.imageUrl ?? meta?.imageUrl;
                        const catSlug = c.categorySlug ?? meta?.categorySlug;
                        return (
                          <div
                            key={c.sku}
                            data-flip-key={c.sku}
                            className="flex items-center justify-between gap-3 rounded-[16px] bg-[var(--surface-1)] p-2"
                          >
                            <div className="flex min-w-0 items-center gap-3">
                              <div className="h-14 w-14 shrink-0 overflow-hidden rounded-[12px]">
                                <ProductMedia
                                  imageKey={imgKey}
                                  imageUrl={imgUrl}
                                  categorySlug={catSlug}
                                  alt={displayName ?? "Bag item"}
                                  size={112}
                                  imgClassName="p-1.5"
                                  iconSizeClass="w-5 h-5"
                                />
                              </div>
                              <div className="min-w-0">
                                {displayName ? (
                                  <div className="truncate text-sm font-semibold text-[var(--ink-primary)]">
                                    {displayName}
                                  </div>
                                ) : (
                                  <div className="flyck-skeleton mb-1 h-4 w-32 rounded-[4px]" />
                                )}
                                <div className="num-slashed truncate text-xs text-[var(--ink-secondary)]">
                                  {displayPack ? `${displayPack} · ` : ""}
                                  {resolvedPrice != null ? formatINR(resolvedPrice * c.quantity, 0) : `Qty ${c.quantity}`}
                                  {c.freshnessTag ? ` · ${c.freshnessTag}` : ""}
                                </div>
                              </div>
                            </div>
                            <div className="inline-flex h-11 shrink-0 items-center rounded-full bg-[var(--surface-3)]">
                              <Pressable
                                onClick={() => void updateCart(c.sku, c.quantity - 1)}
                                aria-label={`Decrease quantity of ${displayName ?? "item"}`}
                                className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full"
                              >
                                <Minus className="h-3.5 w-3.5" />
                              </Pressable>
                              <CountUp value={c.quantity} className="num-slashed min-w-[20px] text-center text-sm font-semibold" />
                              <Pressable
                                onClick={() => void updateCart(c.sku, c.quantity + 1)}
                                aria-label={`Increase quantity of ${displayName ?? "item"}`}
                                className="flex h-11 w-11 cursor-pointer items-center justify-center rounded-full"
                              >
                                <Plus className="h-3.5 w-3.5" />
                              </Pressable>
                            </div>
                          </div>
                        );
                      })}
                    </div>

                    {/* Promo code */}
                    <section className="space-y-2" aria-label="Promo code">
                      <div className="flex gap-2">
                        <input
                          value={couponInput}
                          onChange={(e) => setCouponInput(e.target.value.toUpperCase())}
                          placeholder="Promo code"
                          aria-label="Promo code"
                          className="input-field h-11 min-w-0 flex-1 rounded-[14px] px-4 text-sm uppercase"
                        />
                        <Pressable
                          onClick={() => {
                            setAppliedCouponCode(couponInput);
                            setLockedQuote(null);
                            void fetchBillPreview(couponInput, riderTip);
                          }}
                          className="h-11 cursor-pointer whitespace-nowrap rounded-full bg-[var(--surface-3)] px-5 text-sm font-semibold text-[var(--ink-primary)]"
                        >
                          Apply
                        </Pressable>
                      </div>
                      {bill?.couponMessage && (
                        <p className="px-1 text-[13px] font-medium text-[var(--brand-ink)]">{bill.couponMessage}</p>
                      )}
                      {coupons.length > 0 && !bill?.appliedCoupon && (
                        <button
                          type="button"
                          onClick={() => {
                            const code = coupons[0].code;
                            setCouponInput(code);
                            setAppliedCouponCode(code);
                            void fetchBillPreview(code, riderTip);
                          }}
                          className="inline-flex h-11 cursor-pointer items-center gap-1.5 whitespace-nowrap rounded-full bg-[var(--accent-soft)] px-4 text-[13px] font-semibold text-[var(--ink-primary)]"
                        >
                          <Tag className="h-3.5 w-3.5" /> Use {coupons[0].code}
                        </button>
                      )}
                    </section>

                    {/* Tip and delivery notes */}
                    <section className="space-y-3" aria-label="Tip and delivery notes">
                      <div className="flex items-center justify-between gap-3">
                        <span className="text-sm text-[var(--ink-secondary)]">Tip your delivery partner</span>
                        <div className="flex gap-1.5">
                          {TIP_OPTIONS.map((t) => {
                            const on = riderTip === t;
                            return (
                              <button
                                key={t}
                                type="button"
                                aria-pressed={on}
                                onClick={() => {
                                  setRiderTip(t);
                                  setLockedQuote(null);
                                  void fetchBillPreview(appliedCouponCode, t);
                                }}
                                className={`num-slashed h-11 min-w-11 cursor-pointer whitespace-nowrap rounded-full px-3 text-[13px] font-semibold transition-colors ${
                                  on
                                    ? "bg-[var(--brand)] text-[var(--ink-inverse)]"
                                    : "bg-[var(--surface-3)] text-[var(--ink-secondary)]"
                                }`}
                              >
                                {t === 0 ? "None" : `₹${t}`}
                              </button>
                            );
                          })}
                        </div>
                      </div>
                      <div className="flex flex-wrap gap-2">
                        {INSTRUCTION_PRESETS.map((p) => {
                          const on = deliveryInstructions === p;
                          return (
                            <button
                              key={p}
                              type="button"
                              aria-pressed={on}
                              onClick={() => setDeliveryInstructions(on ? "" : p)}
                              className={`h-11 cursor-pointer whitespace-nowrap rounded-full px-4 text-[13px] font-medium transition-colors ${
                                on
                                  ? "bg-[var(--brand-soft)] text-[var(--brand-ink)]"
                                  : "bg-[var(--surface-3)] text-[var(--ink-secondary)]"
                              }`}
                            >
                              {p}
                            </button>
                          );
                        })}
                      </div>
                    </section>

                    {/* Bill */}
                    {bill && (
                      <dl className="num-slashed space-y-2 rounded-[16px] bg-[var(--surface-3)] p-4 text-sm">
                        <div className="flex justify-between text-[var(--ink-secondary)]">
                          <dt>Items (incl. GST)</dt>
                          <dd>{formatINR(Number(bill.itemTotal), 2)}</dd>
                        </div>
                        <div className="flex justify-between text-[var(--ink-secondary)]">
                          <dt>Delivery</dt>
                          <dd>{Number(bill.deliveryFee) === 0 ? "Free" : formatINR(Number(bill.deliveryFee), 2)}</dd>
                        </div>
                        <div className="flex justify-between text-[var(--ink-secondary)]">
                          <dt>Handling</dt>
                          <dd>{formatINR(Number(bill.handlingFee), 2)}</dd>
                        </div>
                        {Number(bill.smallCartFee) > 0 && (
                          <div className="flex justify-between text-[var(--ink-secondary)]">
                            <dt>Small order fee</dt>
                            <dd>{formatINR(Number(bill.smallCartFee), 2)}</dd>
                          </div>
                        )}
                        {Number(bill.discountAmount) > 0 && (
                          <div className="flex justify-between font-semibold text-[var(--brand-ink)]">
                            <dt>Discount ({bill.appliedCoupon})</dt>
                            <dd>-{formatINR(Number(bill.discountAmount), 2)}</dd>
                          </div>
                        )}
                        {Number(bill.riderTip) > 0 && (
                          <div className="flex justify-between text-[var(--ink-secondary)]">
                            <dt>Tip</dt>
                            <dd>{formatINR(Number(bill.riderTip), 2)}</dd>
                          </div>
                        )}
                        <div className="flex justify-between pt-1 text-base font-bold text-[var(--ink-primary)]">
                          <dt>To pay</dt>
                          <dd>
                            <CountUp value={grandTotal} kind="inr" decimals={2} />
                          </dd>
                        </div>
                      </dl>
                    )}

                    {lockedQuote && (
                      <p className="flex items-center gap-1.5 px-1 text-[13px] font-medium text-[var(--brand-ink)]">
                        <Lock className="h-3.5 w-3.5" /> Price locked for 10 minutes
                      </p>
                    )}

                    <section className="space-y-2" aria-label="Delivery and payment">
                      <input
                        value={address}
                        onChange={(e) => setAddress(e.target.value)}
                        placeholder="Delivery address"
                        aria-label="Delivery address"
                        className="input-field h-12 w-full rounded-[14px] px-4 text-sm"
                      />
                      <select
                        value={paymentMethod}
                        aria-label="Payment method"
                        onChange={(e) => setPaymentMethod(e.target.value as PaymentMethod)}
                        className="input-field h-12 w-full rounded-[14px] px-4 text-sm"
                      >
                        <option value="ONLINE">Online (UPI or card)</option>
                        <option value="COD">Cash on delivery</option>
                      </select>
                    </section>
                  </>
                )}
              </ElasticScrollContainer>

              {cart.length > 0 && (
                <div className="flex shrink-0 gap-2 bg-[var(--surface-1)] px-4 pb-[max(1rem,env(safe-area-inset-bottom))] pt-3">
                  <Pressable
                    disabled={busy}
                    onClick={() => void handleLockQuote()}
                    aria-label="Lock this price for 10 minutes"
                    className="flex h-12 w-12 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] disabled:opacity-50"
                  >
                    <Lock className="h-4 w-4" />
                  </Pressable>
                  <Pressable
                    disabled={busy}
                    onClick={() => void handleCheckout()}
                    className="apple-btn-primary flex h-12 flex-1 cursor-pointer items-center justify-center gap-2 whitespace-nowrap rounded-full text-sm font-bold disabled:opacity-60"
                  >
                    {busy && <Loader2 className="h-4 w-4 animate-spin" />}
                    <span>Checkout</span>
                    <CountUp value={grandTotal} kind="inr" decimals={2} className="num-slashed" />
                  </Pressable>
                </div>
              )}
            </motion.aside>
          </div>
        )}
      </AnimatePresence>

      {/* Modals & Sheets */}
      {storeInfo && (
        <>
          <CommandSearchModal
            open={searchOpen}
            storeId={storeInfo.store.id}
            getCartQty={getCartQty}
            onClose={() => setSearchOpen(false)}
            onSelectCategory={(catSlug, subSlug) =>
              setView({ kind: "BROWSE", categorySlug: catSlug, subSlug })
            }
            onSelectSearchQuery={(q) =>
              setView({ kind: "BROWSE", categorySlug: "ALL", query: q })
            }
            onSelectBrand={(b) =>
              setView({ kind: "BROWSE", categorySlug: "ALL", brand: b })
            }
            onOpenProduct={(slug) => setDetailSlug(slug)}
            onUpdateCart={(sku, qty, name) => void updateCart(sku, qty, name)}
            onTurnIntoDish={() => setAiModalTab("DISH")}
          />

          <ProductDetailSheet
            key={detailSlug ?? "closed"}
            storeId={storeInfo.store.id}
            slugOrSku={detailSlug}
            originRect={detailOriginRect}
            getCartQty={getCartQty}
            onClose={() => {
              setDetailSlug(null);
              setDetailOriginRect(null);
            }}
            onUpdateCart={(sku, qty, name, batchId) =>
              void updateCart(sku, qty, name, batchId)
            }
            onSelectSubstitute={(slug) => openProductDetail(slug)}
          />

          {aiModalTab && (
            <Suspense fallback={null}>
              <AiChefGoalModal
                open={true}
                initialTab={aiModalTab}
                storeId={storeInfo.store.id}
                onClose={() => setAiModalTab(null)}
                onAddItemsToCart={handleBatchAddMultiple}
              />
            </Suspense>
          )}

          {sharedCartOpen && (
            <Suspense fallback={null}>
              <SharedCartModal
                open={sharedCartOpen}
                storeId={storeInfo.store.id}
                catalog={legacyCatalog}
                deliveryAddress={address}
                coords={coords}
                demoPaymentsEnabled={demoPaymentsEnabled}
                onClose={() => setSharedCartOpen(false)}
                onOrderCommitted={() => void refreshAll()}
              />
            </Suspense>
          )}
        </>
      )}

      {pinPickerOpen && (
        <Suspense fallback={null}>
          <DeliveryPinPickerModal
            open={pinPickerOpen}
            initialLat={coords.lat}
            initialLng={coords.lng}
            servicePolygon={storeInfo?.servicePolygon}
            onClose={() => setPinPickerOpen(false)}
            onConfirm={(lat, lng) => {
              setCoords({ lat, lng });
              showToast("Delivery pin updated", "info");
            }}
          />
        </Suspense>
      )}

      {supportOpen && (
        <Suspense fallback={null}>
          <SupportModal
            order={supportOrder}
            orders={orders}
            activeOrderRef={
              supportOrder?.orderReference ??
              activeOrder?.orderReference ??
              null
            }
            onClose={() => {
              setSupportOpen(false);
              setSupportOrder(null);
            }}
            onTicketCreated={() => void refreshAll()}
          />
        </Suspense>
      )}
    </div>
  );
}

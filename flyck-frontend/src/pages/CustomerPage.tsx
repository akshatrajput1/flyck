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
import AnimatedNumber from "../components/ui/AnimatedNumber";
import MorphIcon from "../components/ui/MorphIcon";
import ElasticScrollContainer from "../components/ui/ElasticScrollContainer";
import { useFlipList } from "../components/ui/useFlipList";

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
  { key: "PLACED", label: "Confirmed", statuses: ["PAYMENT_PENDING", "PLACED"] },
  { key: "PICKING", label: "Packing", statuses: ["PICKING", "PACKED"] },
  { key: "DELIVERY", label: "On the way", statuses: ["OUT_FOR_DELIVERY"] },
  { key: "DONE", label: "Delivered", statuses: ["DELIVERED"] },
];

const TIP_OPTIONS = [0, 10, 20, 30, 50];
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
    <div className="min-h-[100dvh] pb-28 md:pb-12">
      <Navbar
        onOpenCockpit={onOpenCockpit}
        onOpenSearch={() => setSearchOpen(true)}
        onOpenPinPicker={() => setPinPickerOpen(true)}
        onOpenAiChef={() => setAiModalTab("DISH")}
        onOpenGoalPlan={() => setAiModalTab("GOAL")}
        onOpenSharedCart={() => setSharedCartOpen(true)}
        onOpenCart={() => setCartOpen(true)}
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
          <section className="apple-card rounded-[24px] p-6 sm:p-10 bg-[var(--flyck-studio)] flex flex-col md:flex-row md:items-end justify-between gap-6">
            <div className="max-w-xl space-y-3">
              <div className="inline-flex items-center gap-1.5 text-xs font-semibold text-[var(--flyck-accent-text)] tabular-nums">
                <MapPin className="w-3.5 h-3.5" />
                {isInitialLoading
                  ? "Checking nearest dark store..."
                  : storeInfo
                    ? `${storeInfo.estimatedDeliveryMinutes} min delivery • ${storeInfo.store.name}`
                    : "Outside delivery zone"}
              </div>
              <h1 className="font-display text-3xl sm:text-5xl font-bold text-[var(--flyck-text)]">
                Fresh essentials. At your door in minutes.
              </h1>
              <p className="text-sm sm:text-base text-[var(--flyck-text-secondary)]">
                Upfront tax-inclusive prices, batch freshness tags, and live road-snapped tracking.
              </p>
            </div>

            <div className="flex flex-wrap gap-2.5 shrink-0">
              <button
                type="button"
                onClick={() =>
                  setView({ kind: "BROWSE", categorySlug: "ALL" })
                }
                className="btn-tactile min-h-[44px] px-5 rounded-full apple-btn-primary text-sm font-semibold cursor-pointer"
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
                <div className="text-sm font-semibold text-[var(--flyck-text)] tabular-nums truncate">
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
                  <p className="text-xs text-[var(--flyck-text-secondary)] tabular-nums">
                    {departments.length} departments across {departments.reduce((s, d) => s + d.skuCount, 0).toLocaleString()} SKUs
                  </p>
                </div>
                <button
                  type="button"
                  onClick={() => setView({ kind: "BROWSE", categorySlug: "ALL" })}
                  className="text-xs font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                >
                  Browse all →
                </button>
              </div>

              <div className="grid grid-cols-4 sm:grid-cols-5 lg:grid-cols-10 gap-2.5 sm:gap-3">
                {departments.slice(0, 20).map((dept) => (
                  <button
                    key={dept.slug}
                    type="button"
                    onClick={() =>
                      setView({ kind: "BROWSE", categorySlug: dept.slug })
                    }
                    className="btn-tactile flex flex-col items-center gap-1.5 text-center cursor-pointer group"
                  >
                    <div className="apple-studio-well w-full aspect-square p-2 overflow-hidden flex items-center justify-center group-hover:bg-[var(--flyck-studio-hover)] transition-colors">
                      <img
                        src={dept.imageUrl}
                        alt={dept.name}
                        loading="lazy"
                        className="w-full h-full object-contain"
                      />
                    </div>
                    <span className="text-[11px] font-medium leading-tight text-[var(--flyck-text)] line-clamp-2">
                      {dept.name.split("&")[0].trim()}
                    </span>
                  </button>
                ))}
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

                  <ElasticScrollContainer
                    axis="x"
                    className="flex gap-3 overflow-x-auto apple-snap-x pb-2 -mx-4 px-4 sm:mx-0 sm:px-0"
                  >
                    {shelf.items.map((item) => (
                      <div key={item.sku} className="apple-snap-item">
                        <ProductCard
                          product={item}
                          compact
                          getCartQty={getCartQty}
                          onUpdateCart={(sku, qty, name, batchId) =>
                            void updateCart(sku, qty, name, batchId)
                          }
                          onOpenDetail={openProductDetail}
                        />
                      </div>
                    ))}
                  </ElasticScrollContainer>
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
          <div className="flex items-center justify-between">
            <h1 className="font-display text-2xl font-bold text-[var(--flyck-text)]">
              Orders & Live Tracking
            </h1>
            <button
              type="button"
              onClick={() => setView({ kind: "HOME" })}
              className="text-xs font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
            >
              Back to shopping
            </button>
          </div>

          {activeOrder && (
            <section className="apple-card rounded-[20px] p-5 space-y-4">
              <div className="flex flex-wrap items-start justify-between gap-3">
                <div>
                  <div className="text-xs font-semibold text-[var(--flyck-accent-text)]">
                    Live Order • {activeOrder.status.replaceAll("_", " ")}
                  </div>
                  <h2 className="font-display text-xl font-bold text-[var(--flyck-text)] tabular-nums">
                    {activeOrder.orderReference}
                  </h2>
                  <p className="text-xs text-[var(--flyck-text-secondary)] mt-1 tabular-nums">
                    {activeOrder.items.length} item(s) • ₹{activeOrder.totalAmount}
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
                      className="h-9 px-3"
                    />
                  )}
                  <button
                    type="button"
                    onClick={() => {
                      void navigator.clipboard?.writeText(activeOrder.deliveryOtp);
                      setCopiedOtp(true);
                      showToast("OTP copied", "info");
                      window.setTimeout(() => setCopiedOtp(false), 1600);
                    }}
                    className="btn-tactile h-9 px-4 rounded-full bg-[var(--surface-3)] border border-[var(--border-subtle)] inline-flex items-center gap-2 text-xs font-mono font-bold text-[var(--ink-primary)] cursor-pointer tabular-nums"
                  >
                    <KeyRound className="w-3.5 h-3.5 text-[var(--ink-primary)]" />
                    OTP {activeOrder.deliveryOtp}
                    <MorphIcon
                      active={copiedOtp}
                      size={12}
                      iconA={<Copy className="w-3 h-3 text-[var(--ink-muted)]" />}
                      iconB={<Check className="w-3 h-3 text-[var(--status-success)]" />}
                    />
                  </button>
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
                    Demo payment webhook (5-minute stock hold active)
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
                      className="h-8 px-3.5 rounded-full apple-btn-primary text-xs font-semibold cursor-pointer"
                    >
                      Pay Success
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
                      className="h-8 px-3 rounded-full bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] text-xs font-semibold cursor-pointer"
                    >
                      Simulate Fail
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
            <div className="apple-card rounded-[18px] p-10 text-center text-sm text-[var(--flyck-text-secondary)]">
              No orders yet. Add essentials to your basket to place your first order.
            </div>
          ) : (
            <div className="space-y-3">
              {orders.map((o) => (
                <div
                  key={o.orderReference}
                  className="apple-card rounded-[16px] p-4 flex flex-wrap items-center justify-between gap-3 text-xs"
                >
                  <div className="space-y-1 tabular-nums">
                    <div className="font-semibold text-sm text-[var(--flyck-text)]">
                      {o.orderReference}{" "}
                      <span className="text-xs font-medium text-[var(--flyck-text-secondary)]">
                        • {o.status}
                      </span>
                    </div>
                    <div className="text-[var(--flyck-text-secondary)]">
                      ₹{o.totalAmount} • {o.paymentMethod} ({o.paymentStatus})
                      {Number(o.refundedAmount ?? 0) > 0 && (
                        <span className="ml-2 text-[var(--flyck-accent-text)] font-semibold">
                          Refunded ₹{Number(o.refundedAmount).toFixed(2)}
                        </span>
                      )}
                    </div>
                    <PaymentStatusBadge
                      summary={paymentSummaries[o.orderReference]}
                      fallbackTxnId={o.paymentTransactionId}
                    />
                    {(o.status === "PAYMENT_PENDING" || pendingRetryOrderRef === o.orderReference) &&
                      o.paymentMethod === "ONLINE" && (
                        <div className="flex items-center gap-2 pt-1">
                          <button
                            type="button"
                            onClick={() => void launchRazorpayFlow(o.orderReference)}
                            className="btn-tactile h-7 px-3 rounded-full apple-btn-primary text-[11px] font-semibold cursor-pointer"
                          >
                            Retry payment
                          </button>
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => void handleSwitchToCod(o.orderReference)}
                            className="btn-tactile h-7 px-3 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] text-[11px] font-semibold cursor-pointer disabled:opacity-50"
                          >
                            Switch to COD
                          </button>
                        </div>
                      )}
                  </div>

                  <div className="flex flex-wrap items-center gap-3">
                    <button
                      type="button"
                      onClick={() => void handleReorder(o)}
                      className="inline-flex items-center gap-1 font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                    >
                      <RotateCcw className="w-3.5 h-3.5" /> Reorder
                    </button>
                    {o.status === "DELIVERED" && (
                      <>
                        <button
                          type="button"
                          onClick={() => void handleDownloadInvoice(o.orderReference)}
                          className="inline-flex items-center gap-1 font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                        >
                          <Download className="w-3.5 h-3.5" /> Download Invoice
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            setSupportOrder(o);
                            setSupportOpen(true);
                          }}
                          className="inline-flex items-center gap-1 font-semibold text-[var(--flyck-text)] underline cursor-pointer"
                        >
                          <LifeBuoy className="w-3.5 h-3.5" /> Refund / Help
                        </button>
                        <div className="flex items-center gap-0.5">
                          {[1, 2, 3, 4, 5].map((star) => (
                            <button
                              key={star}
                              type="button"
                              onClick={() =>
                                void handleRateOrder(o.orderReference, star)
                              }
                              aria-label={`Rate ${star} stars`}
                              className="cursor-pointer"
                            >
                              <Star
                                className={`w-3.5 h-3.5 ${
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
              ))}
            </div>
          )}
        </main>
      )}

      {/* Floating Glass Cart Pill (Mobile thumb zone, above bottom tab bar) */}
      {totalUnits > 0 && !cartOpen && (
        <div className="md:hidden fixed bottom-[72px] inset-x-4 z-30">
          <button
            type="button"
            onClick={() => setCartOpen(true)}
            className="w-full h-12 px-4 rounded-full apple-btn-primary flex items-center justify-between text-sm font-bold tabular-nums cursor-pointer"
            style={{ boxShadow: "var(--shadow-popover)" }}
          >
            <span><AnimatedNumber value={totalUnits} durationMs={180} /> item(s)</span>
            <span className="inline-flex items-center gap-1">
              <AnimatedNumber value={grandTotal} prefix="₹" /> • View Basket →
            </span>
          </button>
        </div>
      )}

      {/* Floating Help pill: clears the mobile cart CTA (bottom-[72px]) and bottom-right toasts */}
      {!supportOpen && !cartOpen && (
        <button
          type="button"
          aria-label="Open Flyck Support"
          onClick={() => {
            setSupportOrder(null);
            setSupportOpen(true);
          }}
          className="fixed z-[70] right-4 bottom-[132px] md:right-auto md:left-6 md:bottom-6 h-10 pl-3 pr-4 rounded-full apple-sheet-glass border apple-hairline inline-flex items-center gap-1.5 text-xs font-semibold text-[var(--flyck-text)] btn-tactile cursor-pointer"
          style={{ boxShadow: "var(--shadow-popover)" }}
        >
          <LifeBuoy className="w-4 h-4 text-[var(--flyck-accent-text)]" /> Help
        </button>
      )}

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
            <button
              key={tab.label}
              type="button"
              onClick={tab.onClick}
              className={`btn-tactile relative flex flex-col items-center justify-center gap-1 min-h-[44px] rounded-[12px] cursor-pointer transition-colors ${
                tab.active
                  ? "text-[var(--ink-primary)] font-bold"
                  : "text-[var(--ink-muted)] hover:text-[var(--ink-primary)]"
              }`}
            >
              {tab.active && (
                <span
                  aria-hidden="true"
                  className="absolute top-1 w-6 h-[2px] rounded-full bg-[var(--accent)]"
                />
              )}
              <Icon className="w-[18px] h-[18px]" />
              <span className="text-[10px] font-medium">{tab.label}</span>
              {tab.badge && (
                <span className="absolute top-1 right-3 min-w-[16px] h-4 px-1 rounded-full apple-btn-primary text-[9px] font-bold flex items-center justify-center tabular-nums">
                  {tab.badge}
                </span>
              )}
            </button>
          );
        })}
      </nav>

      {/* Cart & Checkout Drawer / Bottom Sheet */}
      {cartOpen && (
        <div className="fixed inset-0 z-50 flex items-end md:items-stretch md:justify-end bg-black/40">
          <div
            className="absolute inset-0"
            onClick={() => setCartOpen(false)}
            aria-hidden="true"
          />
          <aside className="relative w-full md:w-[420px] max-h-[90dvh] md:max-h-full apple-sheet-glass border rounded-t-[18px] md:rounded-none md:border-l flex flex-col animate-apple-sheet">
            <div className="h-14 px-5 border-b apple-hairline flex items-center justify-between shrink-0 gap-2">
              <h2 className="font-display text-lg font-bold text-[var(--ink-primary)]">
                Basket (<AnimatedNumber value={totalUnits} durationMs={180} />)
              </h2>
              <div className="flex items-center gap-2">
                {cart.length > 0 && (
                  <HoldToConfirmButton
                    label="Clear"
                    holdingLabel="Hold…"
                    confirmedLabel="Cleared"
                    onConfirm={() => void handleClearCart()}
                    className="h-8 px-3"
                  />
                )}
                <button
                  type="button"
                  onClick={() => setCartOpen(false)}
                  aria-label="Close basket"
                  className="btn-tactile w-8 h-8 rounded-full bg-[var(--surface-3)] flex items-center justify-center cursor-pointer"
                >
                  <X className="w-4 h-4" />
                </button>
              </div>
            </div>

            <ElasticScrollContainer axis="y" className="flex-1 overflow-y-auto p-5 space-y-4">
              {cart.length === 0 ? (
                <p className="text-sm text-[var(--ink-secondary)] text-center py-12">
                  Your basket is empty.
                </p>
              ) : (
                <>
                  <div ref={cartListRef} className="divide-y apple-hairline">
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
                          className="py-3 flex items-center justify-between gap-3"
                        >
                          <div className="flex items-center gap-3 min-w-0">
                            <div className="w-11 h-11 rounded-[8px] overflow-hidden shrink-0">
                              <ProductMedia
                                imageKey={imgKey}
                                imageUrl={imgUrl}
                                categorySlug={catSlug}
                                alt={displayName ?? "Basket item"}
                                size={88}
                                imgClassName="p-1"
                                iconSizeClass="w-5 h-5"
                              />
                            </div>
                            <div className="min-w-0">
                              {displayName ? (
                                <div className="text-xs font-semibold text-[var(--flyck-text)] truncate">
                                  {displayName}
                                </div>
                              ) : (
                                <div className="flyck-skeleton h-3.5 w-32 rounded-[4px] mb-1" />
                              )}
                              <div className="text-[11px] text-[var(--flyck-text-secondary)] tabular-nums">
                                {displayPack ? `${displayPack} • ` : ""}
                                {resolvedPrice != null ? (
                                  <>₹{resolvedPrice.toFixed(0)} × {c.quantity}</>
                                ) : (
                                  <>Qty {c.quantity}</>
                                )}
                                {c.freshnessTag ? ` • ${c.freshnessTag}` : ""}
                              </div>
                            </div>
                          </div>
                          <div className="flex items-center gap-2 shrink-0">
                            <div className="h-8 inline-flex items-center gap-1 px-1 rounded-full bg-[var(--flyck-studio)]">
                              <button
                                type="button"
                                onClick={() => void updateCart(c.sku, c.quantity - 1)}
                                className="w-6 h-6 flex items-center justify-center cursor-pointer"
                              >
                                <Minus className="w-3 h-3" />
                              </button>
                              <span className="text-xs font-semibold tabular-nums min-w-[16px] text-center">
                                {c.quantity}
                              </span>
                              <button
                                type="button"
                                onClick={() => void updateCart(c.sku, c.quantity + 1)}
                                className="w-6 h-6 flex items-center justify-center cursor-pointer"
                              >
                                <Plus className="w-3 h-3" />
                              </button>
                            </div>
                          </div>
                        </div>
                      );
                    })}
                  </div>

                  {/* Coupon */}
                  <div className="space-y-2">
                    <div className="flex gap-2">
                      <input
                        value={couponInput}
                        onChange={(e) => setCouponInput(e.target.value.toUpperCase())}
                        placeholder="Promo code"
                        className="input-field flex-1 h-9 px-3 rounded-[10px] text-xs uppercase"
                      />
                      <button
                        type="button"
                        onClick={() => {
                          setAppliedCouponCode(couponInput);
                          setLockedQuote(null);
                          void fetchBillPreview(couponInput, riderTip);
                        }}
                        className="h-9 px-3.5 rounded-full bg-[var(--flyck-studio)] text-xs font-semibold text-[var(--flyck-text)] cursor-pointer"
                      >
                        Apply
                      </button>
                    </div>
                    {bill?.couponMessage && (
                      <div className="text-[11px] font-medium text-[var(--flyck-accent-text)]">
                        {bill.couponMessage}
                      </div>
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
                        className="inline-flex items-center gap-1 text-[11px] font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                      >
                        <Tag className="w-3 h-3" /> Apply {coupons[0].code}
                      </button>
                    )}
                  </div>

                  {/* Tips & Delivery Instructions */}
                  <div className="space-y-2">
                    <div className="flex items-center justify-between text-xs">
                      <span className="text-[var(--flyck-text-secondary)]">
                        Partner tip
                      </span>
                      <div className="flex gap-1">
                        {TIP_OPTIONS.map((t) => (
                          <button
                            key={t}
                            type="button"
                            onClick={() => {
                              setRiderTip(t);
                              setLockedQuote(null);
                              void fetchBillPreview(appliedCouponCode, t);
                            }}
                            className={`h-7 px-2 rounded-full text-[11px] font-semibold border cursor-pointer tabular-nums ${
                              riderTip === t
                                ? "bg-[var(--flyck-accent)] text-[var(--accent-ink)] border-transparent"
                                : "border-[var(--flyck-border)] bg-[var(--flyck-surface)] text-[var(--flyck-text-secondary)]"
                            }`}
                          >
                            {t === 0 ? "0" : `₹${t}`}
                          </button>
                        ))}
                      </div>
                    </div>
                    <div className="flex flex-wrap gap-1.5">
                      {INSTRUCTION_PRESETS.map((p) => (
                        <button
                          key={p}
                          type="button"
                          onClick={() =>
                            setDeliveryInstructions(deliveryInstructions === p ? "" : p)
                          }
                          className={`px-2.5 py-1 rounded-full text-[11px] border cursor-pointer ${
                            deliveryInstructions === p
                              ? "border-[var(--accent-border-safe)] text-[var(--flyck-accent-text)] bg-[var(--flyck-accent-soft)]"
                              : "border-[var(--flyck-border)] text-[var(--flyck-text-secondary)]"
                          }`}
                        >
                          {p}
                        </button>
                      ))}
                    </div>
                  </div>

                  {/* True-Price Summary */}
                  {bill && (
                    <div className="p-3.5 rounded-[14px] bg-[var(--flyck-studio)] space-y-1.5 text-xs tabular-nums">
                      <div className="flex justify-between text-[var(--flyck-text-secondary)]">
                        <span>Item total (incl. GST)</span>
                        <span>₹{Number(bill.itemTotal).toFixed(2)}</span>
                      </div>
                      <div className="flex justify-between text-[var(--flyck-text-secondary)]">
                        <span>Delivery</span>
                        <span>
                          {Number(bill.deliveryFee) === 0
                            ? "Free"
                            : `₹${Number(bill.deliveryFee).toFixed(2)}`}
                        </span>
                      </div>
                      <div className="flex justify-between text-[var(--flyck-text-secondary)]">
                        <span>Handling</span>
                        <span>₹{Number(bill.handlingFee).toFixed(2)}</span>
                      </div>
                      {Number(bill.smallCartFee) > 0 && (
                        <div className="flex justify-between text-[var(--flyck-text-secondary)]">
                          <span>Small cart fee</span>
                          <span>₹{Number(bill.smallCartFee).toFixed(2)}</span>
                        </div>
                      )}
                      {Number(bill.discountAmount) > 0 && (
                        <div className="flex justify-between text-[var(--flyck-accent-text)] font-semibold">
                          <span>Discount ({bill.appliedCoupon})</span>
                          <span>-₹{Number(bill.discountAmount).toFixed(2)}</span>
                        </div>
                      )}
                      {Number(bill.riderTip) > 0 && (
                        <div className="flex justify-between text-[var(--flyck-text-secondary)]">
                          <span>Partner tip</span>
                          <span>₹{Number(bill.riderTip).toFixed(2)}</span>
                        </div>
                      )}
                      <div className="pt-2 mt-1 border-t apple-hairline flex justify-between text-sm font-bold text-[var(--ink-primary)]">
                        <span>To pay</span>
                        <AnimatedNumber value={grandTotal} decimals={2} prefix="₹" />
                      </div>
                    </div>
                  )}

                  {lockedQuote && (
                    <div className="text-[11px] font-mono text-[var(--flyck-accent-text)] flex items-center gap-1.5">
                      <Lock className="w-3 h-3" /> Quote locked: {lockedQuote.quoteId}
                    </div>
                  )}

                  <div className="space-y-2">
                    <input
                      value={address}
                      onChange={(e) => setAddress(e.target.value)}
                      placeholder="Delivery address"
                      className="input-field w-full h-10 px-3 rounded-[10px] text-xs"
                    />
                    <select
                      value={paymentMethod}
                      onChange={(e) =>
                        setPaymentMethod(e.target.value as PaymentMethod)
                      }
                      className="input-field w-full h-10 px-3 rounded-[10px] text-xs"
                    >
                      <option value="ONLINE">Online (UPI / Card)</option>
                      <option value="COD">Cash on Delivery</option>
                    </select>
                  </div>
                </>
              )}
            </ElasticScrollContainer>

            {cart.length > 0 && (
              <div className="p-4 border-t apple-hairline shrink-0 flex gap-2">
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => void handleLockQuote()}
                  title="Lock 10-min quote"
                  className="btn-tactile h-11 w-11 rounded-full bg-[var(--surface-3)] flex items-center justify-center cursor-pointer"
                >
                  <Lock className="w-4 h-4 text-[var(--ink-primary)]" />
                </button>
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => void handleCheckout()}
                  className="flex-1 h-11 rounded-full apple-btn-primary text-sm font-bold flex items-center justify-center gap-2 cursor-pointer tabular-nums"
                >
                  {busy && <Loader2 className="w-4 h-4 animate-spin" />}
                  <span>Checkout •</span>
                  <AnimatedNumber value={grandTotal} decimals={2} prefix="₹" />
                </button>
              </div>
            )}
          </aside>
        </div>
      )}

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

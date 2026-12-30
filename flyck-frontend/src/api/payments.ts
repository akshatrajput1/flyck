import { apiFetch } from "./client";

export interface OnlinePaymentInitResponse {
  orderId: number;
  orderReference: string;
  razorpayOrderId: string;
  keyId: string;
  amountPaise: number;
  currency: string;
}

export interface VerifyRazorpayPaymentRequest {
  orderReference: string;
  razorpayOrderId: string;
  razorpayPaymentId: string;
  razorpaySignature: string;
}

export interface PaymentSummaryDto {
  orderReference: string;
  gatewayOrderId?: string | null;
  gatewayPaymentId?: string | null;
  paymentStatus?: string | null;
  refundStatus?: string | null;
  refundId?: string | null;
  refundedAmountPaise?: number | null;
}

interface RazorpaySuccessResponse {
  razorpay_order_id: string;
  razorpay_payment_id: string;
  razorpay_signature: string;
}

interface RazorpayFailureResponse {
  error?: { description?: string; reason?: string };
}

interface RazorpayOptions {
  key: string;
  amount: number;
  currency: string;
  name: string;
  description: string;
  order_id: string;
  theme?: { color?: string };
  handler: (response: RazorpaySuccessResponse) => void;
  modal?: { ondismiss?: () => void };
}

interface RazorpayInstance {
  open: () => void;
  on: (event: string, cb: (res: RazorpayFailureResponse) => void) => void;
}

declare global {
  interface Window {
    Razorpay?: new (options: RazorpayOptions) => RazorpayInstance;
  }
}

let scriptPromise: Promise<void> | null = null;

export function loadRazorpayScript(): Promise<void> {
  if (typeof window !== "undefined" && window.Razorpay) {
    return Promise.resolve();
  }
  if (scriptPromise) {
    return scriptPromise;
  }
  scriptPromise = new Promise<void>((resolve, reject) => {
    const existing = document.querySelector<HTMLScriptElement>(
      'script[src="https://checkout.razorpay.com/v1/checkout.js"]',
    );
    if (existing) {
      existing.addEventListener("load", () => resolve(), { once: true });
      existing.addEventListener("error", () => reject(new Error("Failed to load Razorpay Checkout")), { once: true });
      return;
    }
    const script = document.createElement("script");
    script.src = "https://checkout.razorpay.com/v1/checkout.js";
    script.async = true;
    script.onload = () => resolve();
    script.onerror = () => {
      scriptPromise = null;
      reject(new Error("Failed to load Razorpay Checkout script"));
    };
    document.head.appendChild(script);
  });
  return scriptPromise;
}

export function initiateRazorpayPayment(orderReference: string) {
  return apiFetch<OnlinePaymentInitResponse>(
    `/orders/${encodeURIComponent(orderReference)}/payment/initiate`,
    { method: "POST" },
  );
}

export function verifyRazorpayPayment(payload: VerifyRazorpayPaymentRequest) {
  return apiFetch(
    `/orders/${encodeURIComponent(payload.orderReference)}/payment/verify`,
    {
      method: "POST",
      body: JSON.stringify(payload),
    },
  );
}

export function fetchMyPaymentSummaries() {
  return apiFetch<PaymentSummaryDto[]>("/orders/payments/summary");
}

export async function openRazorpayCheckout(
  init: OnlinePaymentInitResponse,
  callbacks: {
    onSuccess: (res: RazorpaySuccessResponse) => void;
    onDismiss: () => void;
    onFailure: (message: string) => void;
  },
): Promise<void> {
  await loadRazorpayScript();
  if (!window.Razorpay) {
    throw new Error("Razorpay Checkout unavailable");
  }
  const rzp = new window.Razorpay({
    key: init.keyId,
    amount: init.amountPaise,
    currency: init.currency,
    name: "Flyck",
    description: `Order ${init.orderReference}`,
    order_id: init.razorpayOrderId,
    theme: { color: "#1C1D20" },
    handler: callbacks.onSuccess,
    modal: { ondismiss: callbacks.onDismiss },
  });
  rzp.on("payment.failed", (evt) => {
    callbacks.onFailure(evt?.error?.description || "Payment was declined. Please retry or switch to COD.");
  });
  rzp.open();
}

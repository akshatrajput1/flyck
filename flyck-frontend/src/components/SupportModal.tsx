import { useEffect, useRef, useState } from "react";
import {
  X,
  Camera,
  Video,
  ShieldAlert,
  ShieldCheck,
  Loader2,
  RefreshCw,
  LifeBuoy,
  Send,
  Mic,
  Download,
  Package,
  Clock,
  Ban,
  FileText,
  Ticket as TicketIcon,
  AlertTriangle,
  MessageSquare,
  Store,
  WifiOff,
} from "lucide-react";
import {
  apiFetch,
  downloadAuthenticatedFile,
  getErrorMessage,
} from "../api/client";
import { uploadMediaViaPresignedPut } from "../api/media";
import { useToast } from "./Toast";
import { GenieDialog } from "../motion";
import CheckmarkDraw from "./ui/CheckmarkDraw";
import type {
  Order,
  SupportCancelConfirmCard,
  SupportCard,
  SupportPolicySource,
  SupportSessionResponse,
  SupportTicket,
  SupportTurnResponse,
  TicketIssueType,
} from "../types/flyck";

interface SupportModalProps {
  /** Optional order preselected (e.g. from a delivered order's "Refund / Help" button). */
  order?: Order | null;
  /** All customer orders, used to resolve a claim card's orderReference for live capture. */
  orders?: Order[];
  /** Active order reference the drawer should start out aware of. */
  activeOrderRef?: string | null;
  onClose: () => void;
  onTicketCreated?: (ticket: SupportTicket) => void;
}

interface SupportChatEntry {
  id: string;
  role: "user" | "assistant";
  content: string;
  cards?: SupportCard[];
  sources?: SupportPolicySource[];
  fallback?: boolean;
  priority?: string | null;
  riskFlag?: string | null;
  ticketRef?: string | null;
  suggestedPrompts?: string[];
}

const QUICK_PROMPTS = [
  "Where is my order?",
  "When will an out-of-stock item return?",
  "Download GST invoice",
  "Item damaged / wrong",
  "Cancel my order",
  "Talk to support",
];

const MAX_MESSAGE_CHARS = 600;

interface SpeechResultLike {
  length: number;
  [index: number]: { transcript?: string };
}

interface SpeechRecognitionEventLike {
  results: ArrayLike<SpeechResultLike>;
}

interface SpeechRecognitionLike {
  lang: string;
  interimResults: boolean;
  continuous: boolean;
  start: () => void;
  stop: () => void;
  onresult: ((event: SpeechRecognitionEventLike) => void) | null;
  onerror: (() => void) | null;
  onend: (() => void) | null;
}

type SpeechRecognitionCtor = new () => SpeechRecognitionLike;

function resolveSpeechCtor(): SpeechRecognitionCtor | undefined {
  if (typeof window === "undefined") return undefined;
  const w = window as unknown as {
    SpeechRecognition?: SpeechRecognitionCtor;
    webkitSpeechRecognition?: SpeechRecognitionCtor;
  };
  return w.SpeechRecognition ?? w.webkitSpeechRecognition;
}

function normalizeIssueType(raw?: string | null): TicketIssueType {
  switch (raw) {
    case "MISSING_ITEM":
    case "DAMAGED_ITEM":
    case "EXPIRED_ITEM":
    case "WRONG_ITEM":
    case "LATE_DELIVERY":
      return raw;
    default:
      return "DAMAGED_ITEM";
  }
}

function priorityBadgeClass(priority?: string | null): string {
  if (priority === "HIGH") {
    return "bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)]";
  }
  if (priority === "MEDIUM") {
    return "bg-[var(--flyck-warn-soft)] text-[var(--flyck-warn)]";
  }
  return "bg-[var(--flyck-studio)] text-[var(--flyck-text-secondary)]";
}

function readErrorStatus(err: unknown): {
  status?: number;
  retryAfterSeconds?: number;
} {
  if (err && typeof err === "object") {
    const e = err as { status?: number; retryAfterSeconds?: number };
    return { status: e.status, retryAfterSeconds: e.retryAfterSeconds };
  }
  return {};
}

export default function SupportModal({
  order,
  orders,
  activeOrderRef,
  onClose,
  onTicketCreated,
}: SupportModalProps) {
  const { showToast } = useToast();

  // ------------------------------------------------------------------ chat state
  const [sessionId, setSessionId] = useState<number | null>(null);
  const [startingSession, setStartingSession] = useState(true);
  const [chatEntries, setChatEntries] = useState<SupportChatEntry[]>([]);
  const [input, setInput] = useState("");
  const [sending, setSending] = useState(false);
  const [chatError, setChatError] = useState("");
  const [rateLimitRemaining, setRateLimitRemaining] = useState(0);
  const [listening, setListening] = useState(false);
  const [actionBusy, setActionBusy] = useState<string | null>(null);
  const recognitionRef = useRef<SpeechRecognitionLike | null>(null);
  const scrollRef = useRef<HTMLDivElement | null>(null);
  const speechCtor = resolveSpeechCtor();

  useEffect(() => {
    if (rateLimitRemaining <= 0) return;
    const timer = window.setTimeout(
      () => setRateLimitRemaining((s) => Math.max(0, s - 1)),
      1000,
    );
    return () => window.clearTimeout(timer);
  }, [rateLimitRemaining]);

  useEffect(() => {
    const node = scrollRef.current;
    if (node) node.scrollTo({ top: node.scrollHeight, behavior: "smooth" });
  }, [chatEntries, sending]);

  useEffect(() => {
    let cancelled = false;
    const start = async () => {
      setStartingSession(true);
      try {
        const sess = await apiFetch<SupportSessionResponse>(
          "/support/chat/sessions",
          {
            method: "POST",
            body: JSON.stringify({
              activeOrderRef: order?.orderReference ?? activeOrderRef ?? null,
            }),
          },
        );
        if (!cancelled) setSessionId(sess.sessionId);
      } catch (err: unknown) {
        if (!cancelled) setChatError(getErrorMessage(err));
      } finally {
        if (!cancelled) setStartingSession(false);
      }
    };
    void start();
    return () => {
      cancelled = true;
    };
  }, [order?.orderReference, activeOrderRef]);

  const handleChatError = (err: unknown) => {
    const { status, retryAfterSeconds } = readErrorStatus(err);
    if (status === 429) {
      const retry = retryAfterSeconds ?? 30;
      setRateLimitRemaining(Math.max(1, retry));
      setChatError("");
      return;
    }
    setChatError(getErrorMessage(err));
  };

  const sendMessage = async (rawText: string, escalate = false) => {
    const text = rawText.trim();
    if (!text || sending || !sessionId || rateLimitRemaining > 0) return;
    setInput("");
    setChatError("");
    setSending(true);
    setChatEntries((prev) => [
      ...prev,
      { id: `u-${Date.now()}`, role: "user", content: text },
    ]);
    try {
      const turn = await apiFetch<SupportTurnResponse>(
        `/support/chat/sessions/${sessionId}/messages`,
        {
          method: "POST",
          body: JSON.stringify({
            message: text.slice(0, MAX_MESSAGE_CHARS),
            escalate: escalate || undefined,
          }),
        },
      );
      setChatEntries((prev) => [
        ...prev,
        {
          id: `a-${Date.now()}`,
          role: "assistant",
          content: turn.reply,
          cards: turn.cards ?? [],
          sources: turn.sources ?? [],
          fallback: turn.fallback,
          priority: turn.priority,
          riskFlag: turn.riskFlag,
          ticketRef: turn.ticketRef,
          suggestedPrompts: turn.suggestedPrompts ?? [],
        },
      ]);
    } catch (err: unknown) {
      handleChatError(err);
    } finally {
      setSending(false);
    }
  };

  const handleConfirmCancel = async (card: SupportCancelConfirmCard) => {
    if (!sessionId || !card.orderReference) return;
    setActionBusy(card.orderReference);
    setChatError("");
    try {
      const turn = await apiFetch<SupportTurnResponse>(
        `/support/chat/sessions/${sessionId}/confirm-cancel`,
        {
          method: "POST",
          body: JSON.stringify({ orderRef: card.orderReference }),
        },
      );
      setChatEntries((prev) => [
        ...prev,
        {
          id: `a-${Date.now()}`,
          role: "assistant",
          content: turn.reply,
          cards: turn.cards ?? [],
          sources: turn.sources ?? [],
          fallback: false,
          priority: turn.priority,
          riskFlag: turn.riskFlag,
        },
      ]);
      showToast("Order cancelled");
    } catch (err: unknown) {
      const { status } = readErrorStatus(err);
      if (status === 409) {
        setChatEntries((prev) => [
          ...prev,
          {
            id: `a-${Date.now()}`,
            role: "assistant",
            content:
              "That order can no longer be cancelled — once picking has started only a post-delivery claim or a human support agent can help.",
            cards: [],
            sources: [],
            fallback: false,
          },
        ]);
      } else {
        handleChatError(err);
      }
    } finally {
      setActionBusy(null);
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
      setChatError(getErrorMessage(err));
    }
  };

  const toggleMic = () => {
    if (!speechCtor) return;
    if (listening) {
      recognitionRef.current?.stop();
      setListening(false);
      return;
    }
    try {
      const rec = new speechCtor();
      rec.lang = "en-IN";
      rec.interimResults = true;
      rec.continuous = false;
      rec.onresult = (event) => {
        let transcript = "";
        for (let i = 0; i < event.results.length; i++) {
          transcript += event.results[i]?.[0]?.transcript ?? "";
        }
        setInput(transcript.slice(0, MAX_MESSAGE_CHARS));
      };
      rec.onerror = () => setListening(false);
      rec.onend = () => setListening(false);
      recognitionRef.current = rec;
      rec.start();
      setListening(true);
    } catch {
      setListening(false);
    }
  };

  // ------------------------------------------------------------------ claim state
  const [claimMode, setClaimMode] = useState(false);
  const [claimOrder, setClaimOrder] = useState<Order | null>(null);
  const [claimSku, setClaimSku] = useState("");
  const [claimIssueType, setClaimIssueType] =
    useState<TicketIssueType>("DAMAGED_ITEM");
  const [claimDescription, setClaimDescription] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [claimError, setClaimError] = useState("");

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const [cameraActive, setCameraActive] = useState(false);
  const [cameraUnavailable, setCameraUnavailable] = useState(false);
  const [capturedPhotoBlob, setCapturedPhotoBlob] = useState<Blob | null>(null);
  const [capturedPhotoUrl, setCapturedPhotoUrl] = useState<string | null>(null);

  const [submittedTicket, setSubmittedTicket] = useState<SupportTicket | null>(
    null,
  );
  const [recordingVideo, setRecordingVideo] = useState(false);
  const [videoCountdown, setVideoCountdown] = useState(0);
  const [uploadingVideo, setUploadingVideo] = useState(false);

  const stopCamera = () => {
    if (streamRef.current) {
      streamRef.current.getTracks().forEach((t) => t.stop());
      streamRef.current = null;
    }
    setCameraActive(false);
  };

  const startLiveCamera = async () => {
    setClaimError("");
    setCameraUnavailable(false);
    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: "environment" },
        audio: false,
      });
      streamRef.current = stream;
      setCameraActive(true);
      window.setTimeout(() => {
        if (videoRef.current) videoRef.current.srcObject = stream;
      }, 40);
    } catch {
      setCameraUnavailable(true);
    }
  };

  const openClaimFor = (
    orderRef?: string | null,
    sku?: string | null,
    issueType?: string | null,
  ) => {
    const target =
      (orders ?? []).find((o) => o.orderReference === orderRef) ??
      order ??
      null;
    if (!target) {
      showToast("Open a delivered order to start a live photo claim", "info");
      return;
    }
    setClaimOrder(target);
    setClaimSku(
      sku && target.items.some((i) => i.sku === sku)
        ? sku
        : (target.items[0]?.sku ?? ""),
    );
    setClaimIssueType(normalizeIssueType(issueType));
    setClaimDescription("");
    setClaimError("");
    setSubmittedTicket(null);
    setCapturedPhotoBlob(null);
    setCapturedPhotoUrl(null);
    setClaimMode(true);
  };

  useEffect(() => {
    if (!claimMode || submittedTicket) return;
    let active = true;
    const initCamera = async () => {
      try {
        const stream = await navigator.mediaDevices.getUserMedia({
          video: { facingMode: "environment" },
          audio: false,
        });
        if (!active) {
          stream.getTracks().forEach((t) => t.stop());
          return;
        }
        streamRef.current = stream;
        setCameraActive(true);
        window.setTimeout(() => {
          if (videoRef.current) videoRef.current.srcObject = stream;
        }, 40);
      } catch {
        if (active) setCameraUnavailable(true);
      }
    };
    void initCamera();
    return () => {
      active = false;
      if (streamRef.current) {
        streamRef.current.getTracks().forEach((t) => t.stop());
        streamRef.current = null;
      }
    };
  }, [claimMode, submittedTicket]);

  const snapLivePhoto = () => {
    const video = videoRef.current;
    const canvas = document.createElement("canvas");
    if (video && video.videoWidth > 0) {
      canvas.width = video.videoWidth;
      canvas.height = video.videoHeight;
      canvas.getContext("2d")?.drawImage(video, 0, 0);
    } else {
      canvas.width = 640;
      canvas.height = 400;
      const ctx = canvas.getContext("2d");
      if (ctx) {
        ctx.fillStyle = "#141416";
        ctx.fillRect(0, 0, 640, 400);
        ctx.fillStyle = "#f5f5f7";
        ctx.font = "bold 18px sans-serif";
        ctx.fillText(
          `Flyck Live Capture • ${claimOrder?.orderReference ?? "ORDER"}`,
          28,
          60,
        );
        ctx.fillStyle = "#a1a1a6";
        ctx.font = "14px monospace";
        ctx.fillText(`SKU: ${claimSku || "ORDER"}`, 28, 100);
        ctx.fillText(`ISSUE: ${claimIssueType}`, 28, 130);
        ctx.fillText(`TIME: ${new Date().toISOString()}`, 28, 160);
      }
    }
    canvas.toBlob(
      (blob) => {
        if (!blob) return;
        setCapturedPhotoBlob(blob);
        setCapturedPhotoUrl(URL.createObjectURL(blob));
        stopCamera();
      },
      "image/jpeg",
      0.92,
    );
  };

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!claimOrder) return;
    if (!capturedPhotoBlob) {
      setClaimError("Capture a live photo first (gallery uploads are disabled).");
      return;
    }
    setSubmitting(true);
    setClaimError("");
    try {
      const uploaded = await uploadMediaViaPresignedPut(
        "refund-claims",
        capturedPhotoBlob,
        `claim-${Date.now()}.jpg`,
        "image/jpeg",
      );
      const created = await apiFetch<SupportTicket>("/support/tickets", {
        method: "POST",
        body: JSON.stringify({
          orderReference: claimOrder.orderReference,
          sku: claimSku || null,
          issueType: claimIssueType,
          description: claimDescription.trim() || null,
          claimPhotoKey: uploaded.objectKey,
        }),
      });
      setSubmittedTicket(created);
      onTicketCreated?.(created);
      showToast(
        created.status === "AUTO_REFUNDED"
          ? `Refund of ₹${created.refundAmount} approved`
          : `Ticket ${created.ticketRef} submitted`,
        "info",
      );
    } catch (err: unknown) {
      setClaimError(getErrorMessage(err));
    } finally {
      setSubmitting(false);
    }
  };

  const record3SecRotationVideo = async () => {
    if (!submittedTicket || recordingVideo || uploadingVideo) return;
    setClaimError("");
    try {
      let stream = streamRef.current;
      if (!stream) {
        try {
          stream = await navigator.mediaDevices.getUserMedia({
            video: { facingMode: "environment" },
            audio: false,
          });
          streamRef.current = stream;
        } catch {
          const canvas = document.createElement("canvas");
          canvas.width = 480;
          canvas.height = 320;
          const ctx = canvas.getContext("2d");
          let frame = 0;
          const drawTimer = window.setInterval(() => {
            if (!ctx) return;
            frame++;
            ctx.fillStyle = "#141416";
            ctx.fillRect(0, 0, 480, 320);
            ctx.strokeStyle = "#16a34a";
            ctx.lineWidth = 3;
            ctx.strokeRect(140 + Math.sin(frame / 4) * 28, 90, 200, 140);
            ctx.fillStyle = "#f5f5f7";
            ctx.font = "14px sans-serif";
            ctx.fillText(`Rotation check • ${submittedTicket.ticketRef}`, 60, 48);
          }, 100);
          stream = canvas.captureStream(15);
          window.setTimeout(() => window.clearInterval(drawTimer), 3300);
        }
      }
      const chunks: Blob[] = [];
      const recorder = new MediaRecorder(stream);
      recorder.ondataavailable = (ev) => {
        if (ev.data.size > 0) chunks.push(ev.data);
      };
      setRecordingVideo(true);
      setVideoCountdown(3);
      const tick = window.setInterval(
        () => setVideoCountdown((c) => Math.max(0, c - 1)),
        1000,
      );
      recorder.onstop = () => {
        window.clearInterval(tick);
        setRecordingVideo(false);
        stopCamera();
        void uploadChallengeVideo(new Blob(chunks, { type: "video/webm" }));
      };
      recorder.start();
      window.setTimeout(() => {
        if (recorder.state !== "inactive") recorder.stop();
      }, 3100);
    } catch (err: unknown) {
      setRecordingVideo(false);
      setClaimError(getErrorMessage(err));
    }
  };

  const uploadChallengeVideo = async (videoBlob: Blob) => {
    if (!submittedTicket) return;
    setUploadingVideo(true);
    try {
      const uploaded = await uploadMediaViaPresignedPut(
        "refund-videos",
        videoBlob,
        `rotation-${submittedTicket.ticketRef}.webm`,
        "video/webm",
      );
      const updated = await apiFetch<SupportTicket>(
        `/support/tickets/${submittedTicket.ticketRef}/video-challenge`,
        {
          method: "POST",
          body: JSON.stringify({ rotationVideoKey: uploaded.objectKey }),
        },
      );
      setSubmittedTicket(updated);
      onTicketCreated?.(updated);
      showToast("Verification video uploaded");
    } catch (err: unknown) {
      setClaimError(getErrorMessage(err));
    } finally {
      setUploadingVideo(false);
    }
  };

  const closeAll = () => {
    stopCamera();
    onClose();
  };

  const contextRef = claimMode
    ? claimOrder?.orderReference ?? null
    : order?.orderReference ?? activeOrderRef ?? null;
  const deliveredOrder =
    order?.status === "DELIVERED"
      ? order
      : (orders ?? []).find((o) => o.status === "DELIVERED") ?? null;

  // ------------------------------------------------------------------ rich cards
  const renderCard = (card: SupportCard, key: string) => {
    switch (card.type) {
      case "order_status":
        return (
          <div
            key={key}
            className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 space-y-1.5"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="font-mono font-bold text-[var(--flyck-text)] inline-flex items-center gap-1.5">
                <Package className="w-3.5 h-3.5" /> {card.orderReference}
              </span>
              <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-studio)] text-[10px] font-bold tracking-wide text-[var(--flyck-text)]">
                {card.status.replaceAll("_", " ")}
              </span>
            </div>
            <div className="text-[11px] text-[var(--flyck-text-secondary)] flex flex-wrap items-center gap-x-2 gap-y-1 tabular-nums">
              <span>Payment: {card.paymentStatus ?? "—"}</span>
              <span>•</span>
              <span>₹{Number(card.totalAmount ?? 0).toFixed(2)}</span>
              <span>•</span>
              <span>{card.itemCount} item(s)</span>
              {Number(card.refundedAmount ?? 0) > 0 && (
                <>
                  <span>•</span>
                  <span>Refunded ₹{Number(card.refundedAmount).toFixed(2)}</span>
                </>
              )}
            </div>
            <div className="text-[11px] font-medium text-[var(--flyck-text)] inline-flex items-center gap-1.5">
              <Clock className="w-3 h-3" /> {card.etaText}
            </div>
            {card.invoiceAvailable && (
              <button
                type="button"
                onClick={() => void handleDownloadInvoice(card.orderReference)}
                className="mt-1 inline-flex items-center gap-1.5 h-8 px-3 rounded-full bg-[var(--flyck-studio)] text-[11px] font-semibold text-[var(--flyck-text)] cursor-pointer"
              >
                <Download className="w-3.5 h-3.5" /> Download GST Invoice
              </button>
            )}
          </div>
        );
      case "restock_eta":
        return (
          <div
            key={key}
            className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 space-y-1.5"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="font-semibold text-[var(--flyck-text)] inline-flex items-center gap-1.5">
                <Store className="w-3.5 h-3.5" />{" "}
                {card.productName ?? "Item availability"}
              </span>
              <span
                className={`px-2 py-0.5 rounded-full text-[10px] font-bold ${
                  card.inStock
                    ? "bg-[var(--flyck-success-soft)] text-[var(--flyck-success)]"
                    : "bg-[var(--flyck-warn-soft)] text-[var(--flyck-warn)]"
                }`}
              >
                {card.inStock
                  ? `In stock · ${card.availableStock}`
                  : "Restock ETA"}
              </span>
            </div>
            {card.sku && (
              <div className="font-mono text-[10px] text-[var(--flyck-text-muted)]">
                {card.sku}
              </div>
            )}
            <p className="text-[11px] text-[var(--flyck-text-secondary)]">
              {card.message}
            </p>
            {!card.inStock && card.openPoQuantity > 0 && (
              <div className="flex flex-wrap gap-1.5 text-[10px] tabular-nums">
                <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-studio)] font-semibold text-[var(--flyck-text)]">
                  Open PO qty: {card.openPoQuantity}
                </span>
                {card.expectedEta && (
                  <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-accent-soft)] font-semibold text-[var(--flyck-text)]">
                    ETA {card.expectedEta.slice(0, 16).replace("T", " ")}
                  </span>
                )}
              </div>
            )}
          </div>
        );
      case "refund_status":
        return (
          <div
            key={key}
            className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 space-y-1.5"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="font-mono font-bold text-[var(--flyck-text)]">
                {card.orderReference ?? "Refund"}
              </span>
              <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-studio)] text-[10px] font-bold text-[var(--flyck-text)]">
                {card.refundStatus}
              </span>
            </div>
            <p className="text-[11px] text-[var(--flyck-text-secondary)]">
              {card.message}
            </p>
            {Number(card.refundedAmount ?? 0) > 0 && (
              <div className="text-[11px] tabular-nums font-semibold text-[var(--flyck-text)]">
                Recorded refund: ₹{Number(card.refundedAmount).toFixed(2)}
              </div>
            )}
            {card.refundId && (
              <div className="font-mono text-[10px] text-[var(--flyck-text-muted)]">
                Refund ref: {card.refundId}
              </div>
            )}
          </div>
        );
      case "invoice":
        return (
          <div
            key={key}
            className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 space-y-1.5"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="font-semibold text-[var(--flyck-text)] inline-flex items-center gap-1.5">
                <FileText className="w-3.5 h-3.5" /> GST invoice
                {card.orderReference ? ` · ${card.orderReference}` : ""}
              </span>
              {card.available && (
                <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-success-soft)] text-[var(--flyck-success)] text-[10px] font-bold">
                  Ready
                </span>
              )}
            </div>
            <p className="text-[11px] text-[var(--flyck-text-secondary)]">
              {card.message}
            </p>
            {card.available && card.orderReference && (
              <button
                type="button"
                onClick={() => void handleDownloadInvoice(card.orderReference!)}
                className="inline-flex items-center gap-1.5 h-9 px-3.5 rounded-full apple-btn-primary text-[11px] font-semibold cursor-pointer"
              >
                <Download className="w-3.5 h-3.5" /> Download GST Invoice
              </button>
            )}
          </div>
        );
      case "cancel_confirm":
        return (
          <div
            key={key}
            className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 space-y-1.5"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="font-mono font-bold text-[var(--flyck-text)]">
                {card.orderReference ?? "Order"}
              </span>
              <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-studio)] text-[10px] font-bold text-[var(--flyck-text)]">
                {card.orderStatus ?? "—"}
              </span>
            </div>
            <p className="text-[11px] text-[var(--flyck-text-secondary)]">
              {card.message}
            </p>
            {card.cancellable && Number(card.refundPreview ?? 0) > 0 && (
              <div className="text-[11px] font-semibold tabular-nums text-[var(--flyck-text)]">
                Refund preview: ₹{Number(card.refundPreview).toFixed(2)}
              </div>
            )}
            {card.cancellable && card.orderReference && (
              <button
                type="button"
                disabled={actionBusy === card.orderReference}
                onClick={() => void handleConfirmCancel(card)}
                className="w-full h-9 rounded-full apple-btn-primary text-[11px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer disabled:opacity-60"
              >
                {actionBusy === card.orderReference ? (
                  <Loader2 className="w-3.5 h-3.5 animate-spin" />
                ) : (
                  <Ban className="w-3.5 h-3.5" />
                )}
                {card.confirmLabel ?? "Confirm Cancel"}
              </button>
            )}
          </div>
        );
      case "claim_prompt":
        return (
          <div
            key={key}
            className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 space-y-1.5"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="font-semibold text-[var(--flyck-text)] inline-flex items-center gap-1.5">
                <Camera className="w-3.5 h-3.5" />{" "}
                {card.productName ?? "Item claim"}
              </span>
              {card.orderReference && (
                <span className="font-mono text-[10px] text-[var(--flyck-text-muted)]">
                  {card.orderReference}
                </span>
              )}
            </div>
            <p className="text-[11px] text-[var(--flyck-text-secondary)]">
              {card.prompt ?? card.message}
            </p>
            {card.eligible && (
              <button
                type="button"
                onClick={() =>
                  openClaimFor(card.orderReference, card.sku, card.issueType)
                }
                className="w-full h-9 rounded-full apple-btn-primary text-[11px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
              >
                <Camera className="w-3.5 h-3.5" /> Upload live photo
              </button>
            )}
          </div>
        );
      case "ticket":
        return (
          <div
            key={key}
            className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 space-y-1.5"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="font-mono font-bold text-[var(--flyck-text)] inline-flex items-center gap-1.5">
                <TicketIcon className="w-3.5 h-3.5" /> {card.ticketRef}
              </span>
              <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-studio)] text-[10px] font-bold text-[var(--flyck-text)]">
                {card.status ?? "OPEN"}
              </span>
            </div>
            {card.aiSummary && (
              <p className="text-[11px] text-[var(--flyck-text-secondary)]">
                {card.aiSummary}
              </p>
            )}
            {!card.aiSummary && card.resolutionNote && (
              <p className="text-[11px] text-[var(--flyck-text-secondary)]">
                {card.resolutionNote}
              </p>
            )}
            <div className="flex flex-wrap items-center gap-1.5">
              {card.aiPriority && (
                <span
                  className={`px-2 py-0.5 rounded-full text-[10px] font-bold ${priorityBadgeClass(card.aiPriority)}`}
                >
                  {card.aiPriority} priority
                </span>
              )}
              {card.riskFlag && card.riskFlag !== "NONE" && (
                <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-studio)] text-[10px] font-semibold text-[var(--flyck-text-secondary)]">
                  {card.riskFlag.replaceAll("_", " ")}
                </span>
              )}
              <button
                type="button"
                onClick={() => void sendMessage("Show my support tickets")}
                className="ml-auto inline-flex items-center gap-1 h-7 px-2.5 rounded-full bg-[var(--flyck-studio)] text-[10px] font-semibold text-[var(--flyck-text)] cursor-pointer"
              >
                <TicketIcon className="w-3 h-3" /> View Ticket
              </button>
            </div>
          </div>
        );
      case "ticket_list":
        return (
          <div key={key} className="space-y-1.5">
            {card.count === 0 ? (
              <div className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 text-[11px] text-[var(--flyck-text-secondary)]">
                No support tickets yet on this account.
              </div>
            ) : (
              card.tickets.map((t, idx) => (
                <div
                  key={`${key}-${t.ticketRef}-${idx}`}
                  className="rounded-[14px] border apple-hairline bg-[var(--flyck-surface)] p-3 space-y-1"
                >
                  <div className="flex items-center justify-between gap-2">
                    <span className="font-mono font-bold text-[var(--flyck-text)]">
                      {t.ticketRef}
                    </span>
                    <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-studio)] text-[10px] font-bold text-[var(--flyck-text)]">
                      {t.status ?? "OPEN"}
                    </span>
                  </div>
                  <div className="text-[11px] text-[var(--flyck-text-secondary)]">
                    {t.orderReference ?? "GENERAL"} •{" "}
                    {(t.issueType ?? "CLAIM").replaceAll("_", " ")}
                    {Number(t.refundAmount ?? 0) > 0
                      ? ` • ₹${Number(t.refundAmount).toFixed(2)}`
                      : ""}
                  </div>
                </div>
              ))
            )}
          </div>
        );
      case "escalation":
        return (
          <div
            key={key}
            className="rounded-[14px] border border-[var(--flyck-warn)]/30 bg-[var(--flyck-warn-soft)] p-3 space-y-1.5"
          >
            <div className="flex items-center justify-between gap-2">
              <span className="font-semibold text-[var(--flyck-text)] inline-flex items-center gap-1.5">
                <AlertTriangle className="w-3.5 h-3.5" /> Human escalation
              </span>
              <span
                className={`px-2 py-0.5 rounded-full text-[10px] font-bold ${priorityBadgeClass(card.priority)}`}
              >
                {card.priority ?? "HIGH"}
              </span>
            </div>
            {card.reasons && card.reasons.length > 0 && (
              <ul className="list-disc pl-4 text-[11px] text-[var(--flyck-text-secondary)] space-y-0.5">
                {card.reasons.slice(0, 3).map((r, i) => (
                  <li key={i}>{r}</li>
                ))}
              </ul>
            )}
            <p className="text-[11px] text-[var(--flyck-text-secondary)]">
              {card.message}
            </p>
            {!card.ticketRef && (
              <button
                type="button"
                onClick={() => void sendMessage("Talk to support", true)}
                className="w-full h-9 rounded-full apple-btn-primary text-[11px] font-semibold inline-flex items-center justify-center gap-1.5 cursor-pointer"
              >
                <LifeBuoy className="w-3.5 h-3.5" /> Create Support Ticket
              </button>
            )}
          </div>
        );
      default:
        return null;
    }
  };

  return (
    <GenieDialog
      open
      onClose={closeAll}
      label="Flyck Support"
      className="fixed inset-x-0 bottom-0 md:static md:mx-auto md:w-[min(30rem,calc(100vw-2rem))]"
    >
      <div className="flex h-[90dvh] flex-col overflow-hidden rounded-t-[24px] bg-[var(--surface-1)] pb-[env(safe-area-inset-bottom)] text-[var(--ink-primary)] shadow-[0_-1px_0_var(--border-subtle)] md:h-[min(44rem,88dvh)] md:rounded-[24px]">
        <div className="flex items-center justify-between gap-2 bg-[var(--surface-2)] p-4">
          <div className="flex items-center gap-2.5 min-w-0">
            <span className="w-9 h-9 rounded-full bg-[var(--flyck-accent-soft)] text-[var(--flyck-accent-text)] flex items-center justify-center shrink-0">
              <LifeBuoy className="w-4 h-4" />
            </span>
            <div className="min-w-0">
              <h3 className="font-display text-base font-bold text-[var(--flyck-text)] truncate">
                Flyck Support
              </h3>
              <p className="num-slashed text-xs text-[var(--flyck-text-secondary)] truncate">
                {claimMode
                  ? `${claimOrder?.orderReference ?? ""} • Photo claim`
                  : contextRef
                    ? `Order ${contextRef}`
                    : "Help with your orders, any time"}
              </p>
            </div>
          </div>
          <div className="flex items-center gap-1.5 shrink-0">
            {claimMode ? (
              <button
                type="button"
                onClick={() => {
                  stopCamera();
                  setClaimMode(false);
                  setSubmittedTicket(null);
                }}
                className="min-h-[44px] px-4 rounded-full bg-[var(--surface-3)] text-xs font-semibold text-[var(--flyck-text)] cursor-pointer whitespace-nowrap"
              >
                Back to chat
              </button>
            ) : (
              deliveredOrder && (
                <button
                  type="button"
                  onClick={() => openClaimFor(deliveredOrder.orderReference)}
                  className="min-h-[44px] px-4 rounded-full bg-[var(--surface-3)] text-xs font-semibold text-[var(--flyck-text)] inline-flex items-center gap-1.5 cursor-pointer whitespace-nowrap"
                >
                  <Camera className="w-3 h-3" /> Photo claim
                </button>
              )
            )}
            <button
              type="button"
              aria-label="Close support"
              onClick={closeAll}
              className="w-11 h-11 rounded-full bg-[var(--surface-3)] flex items-center justify-center cursor-pointer"
            >
              <X className="w-4 h-4" />
            </button>
          </div>
        </div>

        {claimMode ? (
          <div className="flex-1 overflow-y-auto p-4 space-y-4">
            {!submittedTicket ? (
              claimOrder ? (
                <form
                  onSubmit={(e) => void handleSubmit(e)}
                  className="space-y-3.5 text-xs"
                >
                  <div className="grid sm:grid-cols-2 gap-2.5">
                    <div>
                      <label className="block font-medium text-[var(--flyck-text-secondary)] mb-1">
                        Item
                      </label>
                      <select
                        value={claimSku}
                        onChange={(e) => setClaimSku(e.target.value)}
                        className="input-field w-full h-10 px-3 rounded-[10px]"
                      >
                        {claimOrder.items.map((item) => (
                          <option key={item.sku} value={item.sku}>
                            {item.productName} ({item.quantity} × ₹
                            {item.unitPrice})
                          </option>
                        ))}
                        <option value="">General delivery issue</option>
                      </select>
                    </div>
                    <div>
                      <label className="block font-medium text-[var(--flyck-text-secondary)] mb-1">
                        Issue
                      </label>
                      <select
                        value={claimIssueType}
                        onChange={(e) =>
                          setClaimIssueType(e.target.value as TicketIssueType)
                        }
                        className="input-field w-full h-10 px-3 rounded-[10px]"
                      >
                        <option value="DAMAGED_ITEM">Damaged / spilled</option>
                        <option value="EXPIRED_ITEM">Past expiry date</option>
                        <option value="MISSING_ITEM">Missing item</option>
                        <option value="WRONG_ITEM">Wrong item</option>
                        <option value="LATE_DELIVERY">Late delivery</option>
                      </select>
                    </div>
                  </div>

                  <div className="p-3 rounded-[14px] bg-[var(--flyck-studio)] space-y-2.5">
                    <div className="flex items-center justify-between">
                      <span className="font-semibold text-[var(--flyck-text)] inline-flex items-center gap-1.5">
                        <Camera className="w-3.5 h-3.5" /> Live camera proof
                      </span>
                      {capturedPhotoUrl && (
                        <button
                          type="button"
                          onClick={() => {
                            setCapturedPhotoBlob(null);
                            setCapturedPhotoUrl(null);
                            void startLiveCamera();
                          }}
                          className="inline-flex items-center gap-1 font-semibold text-[var(--flyck-accent-text)] cursor-pointer"
                        >
                          <RefreshCw className="w-3 h-3" /> Retake
                        </button>
                      )}
                    </div>

                    {capturedPhotoUrl ? (
                      <img
                        src={capturedPhotoUrl}
                        alt="Captured claim proof"
                        className="w-full h-44 object-cover rounded-[12px]"
                      />
                    ) : (
                      <div className="space-y-2">
                        {cameraActive && !cameraUnavailable ? (
                          <video
                            ref={videoRef}
                            autoPlay
                            playsInline
                            muted
                            className="w-full h-44 object-cover rounded-[12px] bg-black"
                          />
                        ) : (
                          <div className="h-28 rounded-[12px] bg-[var(--flyck-surface)] border apple-hairline flex flex-col items-center justify-center text-center px-4 text-[var(--flyck-text-secondary)]">
                            {cameraUnavailable
                              ? "Camera hardware not available. Click Capture to generate a test frame."
                              : "Opening camera..."}
                          </div>
                        )}
                        <button
                          type="button"
                          onClick={snapLivePhoto}
                          className="w-full h-10 rounded-full border border-[var(--flyck-border-strong)] bg-[var(--flyck-surface)] text-[var(--flyck-text)] font-semibold cursor-pointer inline-flex items-center justify-center gap-1.5"
                        >
                          <Camera className="w-4 h-4" /> Capture photo
                        </button>
                      </div>
                    )}
                  </div>

                  <textarea
                    rows={2}
                    value={claimDescription}
                    onChange={(e) => setClaimDescription(e.target.value)}
                    placeholder="Optional notes about the issue"
                    className="input-field w-full p-3 rounded-[10px]"
                  />

                  {claimError && (
                    <div className="p-2.5 rounded-[10px] bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] font-medium">
                      {claimError}
                    </div>
                  )}

                  <button
                    type="submit"
                    disabled={submitting}
                    className="btn-tactile w-full h-11 rounded-full apple-btn-primary font-semibold inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-50"
                  >
                    {submitting && <Loader2 className="w-4 h-4 animate-spin" />}
                    {submitting ? "Checking your photo..." : "Submit claim"}
                  </button>
                </form>
              ) : (
                <p className="text-xs text-[var(--flyck-text-secondary)]">
                  Select a delivered order to start a live photo claim.
                </p>
              )
            ) : (
              <div className="space-y-4 text-xs">
                <div className="p-4 rounded-[14px] bg-[var(--surface-3)] space-y-2.5">
                  <div className="flex items-center gap-2 text-sm font-semibold text-[var(--flyck-accent-text)]">
                    <CheckmarkDraw size={20} ariaLabel="Claim received" /> Claim received
                  </div>
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <span className="num-slashed font-bold text-[var(--flyck-text)]">
                      {submittedTicket.ticketRef}
                    </span>
                    <span className="num-slashed inline-flex items-center gap-1 font-semibold text-[var(--flyck-accent-text)]">
                      {submittedTicket.riskTier === "LOW" ? (
                        <ShieldCheck className="w-3.5 h-3.5" />
                      ) : (
                        <ShieldAlert className="w-3.5 h-3.5 text-[var(--flyck-warn)]" />
                      )}
                      {submittedTicket.status} • Risk{" "}
                      {submittedTicket.riskScore ?? 0}/100
                    </span>
                  </div>
                  <p className="text-[var(--flyck-text-secondary)]">
                    {submittedTicket.resolutionNote}
                  </p>
                </div>

                {claimError && (
                  <div className="p-2.5 rounded-[10px] bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] font-medium">
                    {claimError}
                  </div>
                )}

                {submittedTicket.requiresVideoChallenge && (
                  <button
                    type="button"
                    disabled={recordingVideo || uploadingVideo}
                    onClick={() => void record3SecRotationVideo()}
                    className="w-full h-11 rounded-full apple-btn-primary font-semibold inline-flex items-center justify-center gap-2 cursor-pointer"
                  >
                    <Video className="w-4 h-4" />
                    {recordingVideo
                      ? `Recording (${videoCountdown}s)...`
                      : uploadingVideo
                        ? "Uploading..."
                        : "Record 3-second rotation video"}
                  </button>
                )}

                <button
                  type="button"
                  onClick={() => {
                    stopCamera();
                    setClaimMode(false);
                    setSubmittedTicket(null);
                  }}
                  className="w-full h-10 rounded-full bg-[var(--flyck-studio)] text-[var(--flyck-text)] font-semibold cursor-pointer"
                >
                  Back to Flyck Support
                </button>
              </div>
            )}
          </div>
        ) : (
          <>
            <div
              ref={scrollRef}
              className="flex-1 overflow-y-auto p-4 space-y-3 text-xs"
            >
              {chatEntries.length === 0 && (
                <div className="rounded-[16px] bg-[var(--flyck-studio)] p-4 space-y-2.5">
                  <div className="font-semibold text-[var(--flyck-text)] inline-flex items-center gap-2">
                    <MessageSquare className="w-4 h-4" /> Ask Flyck Support
                  </div>
                  <p className="text-[11px] text-[var(--flyck-text-secondary)] leading-relaxed">
                    I can check live order status, restock ETAs, GST invoices,
                    refunds and claims using your own Flyck account data. Choose
                    a quick question or type below.
                  </p>
                  {deliveredOrder && (
                    <button
                      type="button"
                      onClick={() =>
                        openClaimFor(deliveredOrder.orderReference)
                      }
                      className="inline-flex items-center gap-1.5 h-9 px-3.5 rounded-full bg-[var(--flyck-surface)] border apple-hairline text-[11px] font-semibold text-[var(--flyck-text)] cursor-pointer"
                    >
                      <Camera className="w-3.5 h-3.5" /> Start live photo claim
                    </button>
                  )}
                </div>
              )}

              {chatEntries.map((entry) =>
                entry.role === "user" ? (
                  <div key={entry.id} className="flex justify-end">
                    <div className="max-w-[85%] rounded-[16px] rounded-br-[6px] bg-[var(--accent)] text-[var(--accent-ink)] px-3.5 py-2.5 font-medium whitespace-pre-wrap break-words">
                      {entry.content}
                    </div>
                  </div>
                ) : (
                  <div key={entry.id} className="space-y-2">
                    <div className="max-w-[92%] rounded-[16px] rounded-bl-[6px] bg-[var(--flyck-studio)] text-[var(--flyck-text)] px-3.5 py-2.5 space-y-1.5">
                      {(entry.fallback ||
                        (entry.priority && entry.priority !== "LOW") ||
                        (entry.riskFlag && entry.riskFlag !== "NONE")) && (
                        <div className="flex flex-wrap items-center gap-1.5">
                          {entry.fallback && (
                            <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-[var(--flyck-warn-soft)] text-[var(--flyck-warn)] text-[10px] font-bold">
                              <WifiOff className="w-3 h-3" /> Offline fallback
                            </span>
                          )}
                          {entry.priority && entry.priority !== "LOW" && (
                            <span
                              className={`px-2 py-0.5 rounded-full text-[10px] font-bold ${priorityBadgeClass(entry.priority)}`}
                            >
                              {entry.priority} priority
                            </span>
                          )}
                          {entry.riskFlag && entry.riskFlag !== "NONE" && (
                            <span className="px-2 py-0.5 rounded-full bg-[var(--flyck-surface)] text-[10px] font-semibold text-[var(--flyck-text-secondary)]">
                              {entry.riskFlag.replaceAll("_", " ")}
                            </span>
                          )}
                        </div>
                      )}
                      <div className="whitespace-pre-wrap break-words leading-relaxed">
                        {entry.content}
                      </div>
                    </div>

                    {entry.cards && entry.cards.length > 0 && (
                      <div className="space-y-2">
                        {entry.cards.map((card, idx) =>
                          renderCard(
                            card,
                            `${entry.id}-${card.type}-${idx}`,
                          ),
                        )}
                      </div>
                    )}

                    {entry.ticketRef && (
                      <button
                        type="button"
                        onClick={() => void sendMessage("Show my support tickets")}
                        className="inline-flex items-center gap-1.5 h-8 px-3 rounded-full bg-[var(--flyck-accent-soft)] text-[11px] font-bold text-[var(--flyck-text)] cursor-pointer"
                      >
                        <TicketIcon className="w-3.5 h-3.5" /> View Ticket ·{" "}
                        {entry.ticketRef}
                      </button>
                    )}

                    {entry.sources && entry.sources.length > 0 && (
                      <div className="flex flex-wrap items-center gap-1.5">
                        <span className="text-[10px] font-semibold uppercase tracking-wide text-[var(--flyck-text-muted)]">
                          Policy sources
                        </span>
                        {entry.sources.map((src, idx) => (
                          <span
                            key={`${src.topic}-${idx}`}
                            title={`${src.title} (score ${src.score})`}
                            className="px-2 py-0.5 rounded-full bg-[var(--flyck-surface)] border apple-hairline text-[10px] font-medium text-[var(--flyck-text-secondary)]"
                          >
                            #{src.topic} · {src.title}
                          </span>
                        ))}
                      </div>
                    )}
                  </div>
                ),
              )}

              {sending && (
                <div className="inline-flex items-center gap-2 text-[11px] text-[var(--flyck-text-secondary)]">
                  <Loader2 className="w-3.5 h-3.5 animate-spin" /> Flyck
                  Support is checking live data...
                </div>
              )}
            </div>

            <div className="bg-[var(--surface-2)] p-3 space-y-2">
              <div className="flex gap-1.5 overflow-x-auto pb-1 [scrollbar-width:none]">
                {QUICK_PROMPTS.map((prompt) => (
                  <button
                    key={prompt}
                    type="button"
                    disabled={!sessionId || sending || rateLimitRemaining > 0}
                    onClick={() => void sendMessage(prompt)}
                    className="shrink-0 h-8 px-3 rounded-full bg-[var(--flyck-studio)] text-[11px] font-semibold text-[var(--flyck-text)] hover:bg-[var(--flyck-studio-hover)] cursor-pointer disabled:opacity-50"
                  >
                    {prompt}
                  </button>
                ))}
              </div>

              {rateLimitRemaining > 0 && (
                <div className="p-2.5 rounded-[10px] bg-[var(--flyck-warn-soft)] text-[var(--flyck-warn)] text-[11px] font-semibold tabular-nums">
                  Too many support messages. Try again in {rateLimitRemaining}s.
                </div>
              )}

              {chatError && (
                <div className="p-2.5 rounded-[10px] bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] text-[11px] font-medium">
                  {chatError}
                </div>
              )}

              <form
                onSubmit={(e) => {
                  e.preventDefault();
                  void sendMessage(input);
                }}
                className="flex items-center gap-2"
              >
                <input
                  value={input}
                  onChange={(e) =>
                    setInput(e.target.value.slice(0, MAX_MESSAGE_CHARS))
                  }
                  maxLength={MAX_MESSAGE_CHARS}
                  disabled={
                    !sessionId || sending || rateLimitRemaining > 0
                  }
                  placeholder={
                    startingSession
                      ? "Connecting to Flyck Support..."
                      : "Ask about orders, refunds, invoices…"
                  }
                  className="input-field flex-1 h-11 px-3.5 rounded-full text-xs"
                />
                {speechCtor && (
                  <button
                    type="button"
                    aria-label={listening ? "Stop voice input" : "Speak your question"}
                    onClick={toggleMic}
                    disabled={!sessionId || rateLimitRemaining > 0}
                    className={`w-10 h-10 rounded-full flex items-center justify-center cursor-pointer disabled:opacity-50 ${
                      listening
                        ? "bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)]"
                        : "bg-[var(--flyck-studio)] text-[var(--flyck-text)]"
                    }`}
                  >
                    <Mic className="w-4 h-4" />
                  </button>
                )}
                <button
                  type="submit"
                  aria-label="Send message"
                  disabled={
                    !sessionId ||
                    sending ||
                    !input.trim() ||
                    rateLimitRemaining > 0
                  }
                  className="w-10 h-10 rounded-full apple-btn-primary flex items-center justify-center cursor-pointer disabled:opacity-50"
                >
                  {sending ? (
                    <Loader2 className="w-4 h-4 animate-spin" />
                  ) : (
                    <Send className="w-4 h-4" />
                  )}
                </button>
              </form>
            </div>
          </>
        )}
      </div>
    </GenieDialog>
  );
}

import { useEffect, useRef, useState } from "react";
import {
  X,
  CheckCircle2,
  Camera,
  Video,
  ShieldAlert,
  ShieldCheck,
  Loader2,
  RefreshCw,
} from "lucide-react";
import { apiFetch, getErrorMessage } from "../api/client";
import { uploadMediaViaPresignedPut } from "../api/media";
import { useToast } from "./Toast";
import type { Order, SupportTicket, TicketIssueType } from "../types/flyck";

interface SupportModalProps {
  order: Order;
  onClose: () => void;
  onTicketCreated: (ticket: SupportTicket) => void;
}

export default function SupportModal({
  order,
  onClose,
  onTicketCreated,
}: SupportModalProps) {
  const { showToast } = useToast();
  const [selectedSku, setSelectedSku] = useState(order.items[0]?.sku ?? "");
  const [issueType, setIssueType] = useState<TicketIssueType>("DAMAGED_ITEM");
  const [description, setDescription] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState("");

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const [cameraActive, setCameraActive] = useState(false);
  const [cameraUnavailable, setCameraUnavailable] = useState(false);
  const [capturedPhotoBlob, setCapturedPhotoBlob] = useState<Blob | null>(null);
  const [capturedPhotoUrl, setCapturedPhotoUrl] = useState<string | null>(null);

  const [submittedTicket, setSubmittedTicket] = useState<SupportTicket | null>(null);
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
    setError("");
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

  useEffect(() => {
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
  }, []);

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
        ctx.fillText(`Flyck Live Capture • ${order.orderReference}`, 28, 60);
        ctx.fillStyle = "#a1a1a6";
        ctx.font = "14px monospace";
        ctx.fillText(`SKU: ${selectedSku || "ORDER"}`, 28, 100);
        ctx.fillText(`ISSUE: ${issueType}`, 28, 130);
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
    if (!capturedPhotoBlob) {
      setError("Capture a live photo first (gallery uploads are disabled).");
      return;
    }
    setSubmitting(true);
    setError("");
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
          orderReference: order.orderReference,
          sku: selectedSku || null,
          issueType,
          description: description.trim() || null,
          claimPhotoKey: uploaded.objectKey,
        }),
      });
      setSubmittedTicket(created);
      onTicketCreated(created);
      showToast(
        created.status === "AUTO_REFUNDED"
          ? `Refund of ₹${created.refundAmount} approved`
          : `Ticket ${created.ticketRef} submitted`,
        "info",
      );
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setSubmitting(false);
    }
  };

  const record3SecRotationVideo = async () => {
    if (!submittedTicket || recordingVideo || uploadingVideo) return;
    setError("");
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
      const tick = window.setInterval(() => setVideoCountdown((c) => Math.max(0, c - 1)), 1000);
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
      setError(getErrorMessage(err));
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
      onTicketCreated(updated);
      showToast("Verification video uploaded");
    } catch (err: unknown) {
      setError(getErrorMessage(err));
    } finally {
      setUploadingVideo(false);
    }
  };

  return (
    <div className="fixed inset-0 z-50 flex items-end md:items-center justify-center bg-black/40 p-0 md:p-4">
      <div className="absolute inset-0" onClick={() => { stopCamera(); onClose(); }} aria-hidden="true" />
      <div className="relative w-full md:max-w-lg max-h-[90dvh] overflow-y-auto apple-sheet-glass border rounded-t-[18px] md:rounded-[18px] p-5 space-y-4 animate-apple-sheet">
        <div className="flex items-center justify-between">
          <div>
            <h3 className="font-display text-lg font-bold text-[var(--flyck-text)]">
              Order Support
            </h3>
            <p className="text-xs text-[var(--flyck-text-secondary)] tabular-nums">
              {order.orderReference} • Live photo verification
            </p>
          </div>
          <button
            type="button"
            onClick={() => { stopCamera(); onClose(); }}
            className="w-9 h-9 rounded-full bg-[var(--flyck-studio)] flex items-center justify-center cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        {!submittedTicket ? (
          <form onSubmit={(e) => void handleSubmit(e)} className="space-y-3.5 text-xs">
            <div className="grid sm:grid-cols-2 gap-2.5">
              <div>
                <label className="block font-medium text-[var(--flyck-text-secondary)] mb-1">
                  Item
                </label>
                <select
                  value={selectedSku}
                  onChange={(e) => setSelectedSku(e.target.value)}
                  className="input-field w-full h-10 px-3 rounded-[10px]"
                >
                  {order.items.map((item) => (
                    <option key={item.sku} value={item.sku}>
                      {item.productName} ({item.quantity} × ₹{item.unitPrice})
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
                  value={issueType}
                  onChange={(e) => setIssueType(e.target.value as TicketIssueType)}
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
              value={description}
              onChange={(e) => setDescription(e.target.value)}
              placeholder="Optional notes about the issue"
              className="input-field w-full p-3 rounded-[10px]"
            />

            {error && (
              <div className="p-2.5 rounded-[10px] bg-[var(--flyck-danger-soft)] text-[var(--flyck-danger)] font-medium">
                {error}
              </div>
            )}

            <button
              type="submit"
              disabled={submitting}
              className="btn-tactile w-full h-11 rounded-full apple-btn-primary font-semibold inline-flex items-center justify-center gap-2 cursor-pointer disabled:opacity-50"
            >
              {submitting ? <Loader2 className="w-4 h-4 animate-spin" /> : <CheckCircle2 className="w-4 h-4" />}
              {submitting ? "Verifying..." : "Submit claim"}
            </button>
          </form>
        ) : (
          <div className="space-y-4 text-xs">
            <div className="p-4 rounded-[14px] bg-[var(--flyck-studio)] space-y-2.5">
              <div className="flex items-center justify-between">
                <span className="font-mono font-bold text-[var(--flyck-text)]">
                  {submittedTicket.ticketRef}
                </span>
                <span className="inline-flex items-center gap-1 font-semibold text-[var(--flyck-accent-text)] tabular-nums">
                  {submittedTicket.riskTier === "LOW" ? (
                    <ShieldCheck className="w-3.5 h-3.5" />
                  ) : (
                    <ShieldAlert className="w-3.5 h-3.5 text-[var(--flyck-warn)]" />
                  )}
                  {submittedTicket.status} • Risk {submittedTicket.riskScore ?? 0}/100
                </span>
              </div>
              <p className="text-[var(--flyck-text-secondary)]">
                {submittedTicket.resolutionNote}
              </p>
            </div>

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
              onClick={() => { stopCamera(); onClose(); }}
              className="w-full h-10 rounded-full bg-[var(--flyck-studio)] text-[var(--flyck-text)] font-semibold cursor-pointer"
            >
              Done
            </button>
          </div>
        )}
      </div>
    </div>
  );
}

import { useEffect, useState } from "react";
import "leaflet/dist/leaflet.css";
import { MapContainer, Marker, Polygon, TileLayer, useMapEvents } from "react-leaflet";
import L from "leaflet";
import { X, MapPin } from "lucide-react";
import { Pressable } from "../../motion";

const TILE_URL = "https://tile.openstreetmap.org/{z}/{x}/{y}.png";

const PIN_ICON = L.divIcon({
  className: "flyck-pin-picker-icon",
  html: `<div style="width:20px;height:20px;border-radius:9999px;background:#FFC928;border:3px solid #1C1D20;"></div>`,
  iconSize: [20, 20],
  iconAnchor: [10, 10],
});

function ClickHandler({ onSelect }: { onSelect: (lat: number, lng: number) => void }) {
  useMapEvents({
    click(e) {
      onSelect(Number(e.latlng.lat.toFixed(6)), Number(e.latlng.lng.toFixed(6)));
    },
  });
  return null;
}

interface DeliveryPinPickerModalProps {
  open: boolean;
  initialLat: number;
  initialLng: number;
  servicePolygon?: [number, number][];
  onClose: () => void;
  onConfirm: (lat: number, lng: number) => void;
}

/**
 * Concentric radii: panel 28px = map frame 16px + 12px padding.
 * The map keeps Leaflet with OpenStreetMap tiles; only the chrome around it is styled.
 */
export default function DeliveryPinPickerModal({
  open,
  initialLat,
  initialLng,
  servicePolygon,
  onClose,
  onConfirm,
}: DeliveryPinPickerModalProps) {
  const [pin, setPin] = useState({ lat: initialLat, lng: initialLng });

  useEffect(() => {
    if (!open) return;
    const onKey = (event: KeyboardEvent) => {
      if (event.key === "Escape") onClose();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [open, onClose]);

  if (!open) return null;

  return (
    <div className="fixed inset-0 z-50 flex items-end justify-center p-0 md:items-center md:p-4">
      <div
        className="absolute inset-0 animate-apple-fade bg-[var(--scrim)]"
        onClick={onClose}
        aria-hidden="true"
      />
      <div
        role="dialog"
        aria-modal="true"
        aria-label="Choose delivery pin"
        style={{ boxShadow: "var(--rim), var(--shadow-overlay)" }}
        className="animate-apple-sheet relative w-full max-h-[92dvh] space-y-3 overflow-y-auto rounded-t-[28px] bg-[var(--surface-2)] p-3 pb-[max(0.75rem,env(safe-area-inset-bottom))] md:max-w-2xl md:rounded-[28px]"
      >
        <div className="flex items-start justify-between gap-3 px-2 pt-2">
          <div className="min-w-0">
            <h3 className="font-display text-lg font-bold text-[var(--ink-primary)]">Delivery pin</h3>
            <p className="mt-0.5 text-sm text-[var(--ink-secondary)]">
              Tap inside the shaded area to set exactly where we drop your order.
            </p>
          </div>
          <Pressable
            onClick={onClose}
            aria-label="Close pin picker"
            className="flex h-11 w-11 shrink-0 cursor-pointer items-center justify-center rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)]"
          >
            <X className="h-4 w-4" />
          </Pressable>
        </div>

        <div className="h-72 overflow-hidden rounded-[16px] bg-[var(--surface-3)] sm:h-80">
          <MapContainer center={[pin.lat, pin.lng]} zoom={13} className="h-full w-full">
            <TileLayer
              url={TILE_URL}
              attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OSM</a>'
            />
            <ClickHandler onSelect={(lat, lng) => setPin({ lat, lng })} />
            {servicePolygon && servicePolygon.length > 2 && (
              <Polygon
                positions={servicePolygon}
                pathOptions={{
                  color: "#1C1D20",
                  weight: 2,
                  fillColor: "#FFC928",
                  fillOpacity: 0.16,
                }}
              />
            )}
            <Marker position={[pin.lat, pin.lng]} icon={PIN_ICON} />
          </MapContainer>
        </div>

        <div className="flex flex-col gap-3 rounded-[16px] bg-[var(--surface-3)] p-3 sm:flex-row sm:items-center sm:justify-between">
          <div className="flex min-w-0 items-center gap-2.5 text-sm text-[var(--ink-primary)]">
            <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-full bg-[var(--brand-soft)] text-[var(--brand-ink)]">
              <MapPin className="h-4 w-4" />
            </span>
            <span className="min-w-0">
              <span className="block font-semibold">Drop location</span>
              <span className="num-slashed block truncate text-xs text-[var(--ink-secondary)]">
                {pin.lat.toFixed(5)}, {pin.lng.toFixed(5)}
              </span>
            </span>
          </div>
          <div className="flex gap-2">
            <Pressable
              onClick={onClose}
              className="h-11 min-w-[44px] flex-1 cursor-pointer whitespace-nowrap rounded-full bg-[var(--surface-2)] px-5 text-sm font-semibold text-[var(--ink-primary)] sm:flex-none"
            >
              Cancel
            </Pressable>
            <Pressable
              onClick={() => {
                onConfirm(pin.lat, pin.lng);
                onClose();
              }}
              className="apple-btn-primary h-11 min-w-[44px] flex-1 cursor-pointer whitespace-nowrap rounded-full px-6 text-sm font-bold sm:flex-none"
            >
              Confirm pin
            </Pressable>
          </div>
        </div>
      </div>
    </div>
  );
}

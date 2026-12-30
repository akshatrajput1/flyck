import { useState } from "react";
import { MapContainer, Marker, Polygon, TileLayer, useMapEvents } from "react-leaflet";
import L from "leaflet";
import { X, Check } from "lucide-react";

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

export default function DeliveryPinPickerModal({
  open,
  initialLat,
  initialLng,
  servicePolygon,
  onClose,
  onConfirm,
}: DeliveryPinPickerModalProps) {
  const [pin, setPin] = useState({ lat: initialLat, lng: initialLng });

  if (!open) return null;

  return (
    <div className="fixed inset-0 z-50 flex items-end md:items-center justify-center bg-black/45 p-0 md:p-4">
      <div className="absolute inset-0 animate-apple-fade" onClick={onClose} aria-hidden="true" />
      <div className="relative w-full md:max-w-2xl apple-sheet-glass border rounded-t-[24px] md:rounded-[24px] p-5 sm:p-6 space-y-4 animate-apple-sheet">
        <div className="flex items-center justify-between">
          <div>
            <h3 className="font-display text-lg font-bold text-[var(--ink-primary)]">
              Delivery Pin
            </h3>
            <p className="text-xs text-[var(--ink-secondary)] mt-1">
              Tap inside the highlighted zone to set your exact drop location.
            </p>
          </div>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close pin picker"
            className="btn-tactile w-9 h-9 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] flex items-center justify-center cursor-pointer"
          >
            <X className="w-4 h-4" />
          </button>
        </div>

        <div className="h-80 rounded-[12px] overflow-hidden border border-[var(--border-subtle)]">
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

        <div className="flex flex-wrap items-center justify-between gap-3 text-xs">
          <span className="font-mono text-[var(--ink-secondary)] tabular-nums">
            {pin.lat.toFixed(5)}, {pin.lng.toFixed(5)}
          </span>
          <div className="flex gap-2">
            <button
              type="button"
              onClick={onClose}
              className="btn-tactile h-10 px-4 rounded-full bg-[var(--surface-3)] text-[var(--ink-primary)] font-semibold cursor-pointer"
            >
              Cancel
            </button>
            <button
              type="button"
              onClick={() => {
                onConfirm(pin.lat, pin.lng);
                onClose();
              }}
              className="h-10 px-5 rounded-full apple-btn-primary font-bold inline-flex items-center gap-1 cursor-pointer"
            >
              <Check className="w-4 h-4" /> Confirm pin
            </button>
          </div>
        </div>
      </div>
    </div>
  );
}

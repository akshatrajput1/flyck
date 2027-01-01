import { useEffect, useMemo, useRef, useState } from "react";
import "leaflet/dist/leaflet.css";
import {
  MapContainer,
  Marker,
  Polyline,
  TileLayer,
  useMap,
  useMapEvents,
} from "react-leaflet";
import L, {
  type LatLngBoundsExpression,
  type Marker as LeafletMarker,
} from "leaflet";
import { bearingDegrees, lerpAngle } from "../../lib/osrm";
import type { LatLngPoint, OsrmRoute } from "../../types/tracking";

interface FlyckLiveMapProps {
  storeLocation: LatLngPoint;
  customerLocation: LatLngPoint;
  riderLocation: LatLngPoint | null;
  riderHeading?: number;
  route: OsrmRoute | null;
  /** Duration in ms to smoothly glide between STOMP GPS pings */
  animationDurationMs?: number;
  /** Height & styling wrapper (MUST resolve to a non-zero height) */
  className?: string;
  /** Optional customer/rider badge label */
  statusLabel?: string;
}

const DARK_TILE_URL =
  "https://tile.openstreetmap.org/{z}/{x}/{y}.png";

const STORE_ICON = L.divIcon({
  className: "flyck-store-icon",
  html: `
    <div style="
      width: 28px; height: 28px; border-radius: 8px;
      background: #1C1D20; border: 2px solid #FFC928;
      display: flex; align-items: center; justify-content: center;
      color: #FFC928; font-weight: 800; font-size: 13px;
    ">F</div>
  `,
  iconSize: [28, 28],
  iconAnchor: [14, 14],
});

const CUSTOMER_ICON = L.divIcon({
  className: "flyck-customer-icon",
  html: `
    <div style="position: relative; width: 20px; height: 20px;">
      <div class="flyck-pin-pulse"></div>
      <div style="
        position: absolute; inset: 3px; border-radius: 9999px;
        background: #FFC928; border: 2.5px solid #1C1D20;
      "></div>
    </div>
  `,
  iconSize: [20, 20],
  iconAnchor: [10, 10],
});

/** Keeps Leaflet tiles from turning grey when rendered inside tabs, sheets, or modals */
function MapResizeGuard() {
  const map = useMap();

  useEffect(() => {
    const container = map.getContainer();
    const ro = new ResizeObserver(() => {
      map.invalidateSize({ animate: false });
    });
    ro.observe(container);
    // Catch transition-end layouts on mobile drawers/sheets
    const timer = window.setTimeout(
      () => map.invalidateSize({ animate: false }),
      250,
    );
    return () => {
      ro.disconnect();
      window.clearTimeout(timer);
    };
  }, [map]);

  return null;
}

interface ViewportControllerProps {
  storeLocation: LatLngPoint;
  customerLocation: LatLngPoint;
  route: OsrmRoute | null;
  riderLocation: LatLngPoint | null;
  followRider: boolean;
  onUserPan: () => void;
}

function ViewportController({
  storeLocation,
  customerLocation,
  route,
  riderLocation,
  followRider,
  onUserPan,
}: ViewportControllerProps) {
  const map = useMap();
  const hasFitOnce = useRef(false);

  useMapEvents({
    dragstart: () => onUserPan(),
    zoomstart: (e) => {
      // Only unlock follow when user interacts (Leaflet programmatic moves have no originalEvent)
      if ((e as unknown as { originalEvent?: Event }).originalEvent) {
        onUserPan();
      }
    },
  });

  // Fit entire route once when available (or when store/customer changes)
  useEffect(() => {
    const points: [number, number][] = route?.coordinates?.length
      ? route.coordinates
      : [
          [storeLocation.lat, storeLocation.lng],
          [customerLocation.lat, customerLocation.lng],
        ];
    const bounds: LatLngBoundsExpression = L.latLngBounds(points);
    if (!hasFitOnce.current || points.length >= 2) {
      map.fitBounds(bounds, { padding: [48, 48], maxZoom: 16, animate: true });
      hasFitOnce.current = true;
    }
  }, [
    map,
    route,
    storeLocation.lat,
    storeLocation.lng,
    customerLocation.lat,
    customerLocation.lng,
  ]);

  // Smoothly pan to keep rider framed when follow mode is active
  const riderLat = riderLocation?.lat;
  const riderLng = riderLocation?.lng;
  useEffect(() => {
    if (!followRider || riderLat === undefined || riderLng === undefined) return;
    map.panTo([riderLat, riderLng], {
      animate: true,
      duration: 0.6,
    });
  }, [map, followRider, riderLat, riderLng]);

  return null;
}

interface AnimatedRiderMarkerProps {
  target: LatLngPoint;
  targetHeading?: number;
  durationMs: number;
}

function AnimatedRiderMarker({
  target,
  targetHeading,
  durationMs,
}: AnimatedRiderMarkerProps) {
  const markerRef = useRef<LeafletMarker | null>(null);
  const currentPosRef = useRef<LatLngPoint>({
    lat: target.lat,
    lng: target.lng,
  });
  const currentHeadingRef = useRef<number>(targetHeading ?? 0);
  const [initialPos] = useState<[number, number]>(() => [target.lat, target.lng]);
  const rafRef = useRef<number | null>(null);

  const riderIcon = useMemo(
    () =>
      L.divIcon({
        className: "flyck-rider-icon",
        html: `
          <div class="flyck-rider-arrow" style="transform: rotate(0deg);">
            <svg width="16" height="16" viewBox="0 0 24 24" fill="none">
              <path d="M12 2L20 21L12 16.5L4 21L12 2Z" fill="#FFC928" />
            </svg>
          </div>
        `,
        iconSize: [34, 34],
        iconAnchor: [17, 17],
      }),
    [],
  );

  useEffect(() => {
    const marker = markerRef.current;
    if (!marker) return;

    const startLat = currentPosRef.current.lat;
    const startLng = currentPosRef.current.lng;
    const startHeading = currentHeadingRef.current;

    const endLat = target.lat;
    const endLng = target.lng;
    const endHeading =
      typeof targetHeading === "number" && Number.isFinite(targetHeading)
        ? targetHeading
        : Math.hypot(endLat - startLat, endLng - startLng) > 1e-6
          ? bearingDegrees(
              { lat: startLat, lng: startLng },
              { lat: endLat, lng: endLng },
            )
          : startHeading;

    if (rafRef.current !== null) {
      window.cancelAnimationFrame(rafRef.current);
    }

    // Snap immediately if first jump is huge (> ~1.5 km) so marker doesn't fly across the city
    if (Math.hypot(endLat - startLat, endLng - startLng) > 0.015) {
      currentPosRef.current = { lat: endLat, lng: endLng };
      currentHeadingRef.current = endHeading;
      marker.setLatLng([endLat, endLng]);
      const arrow = marker
        .getElement()
        ?.querySelector(".flyck-rider-arrow") as HTMLElement | null;
      if (arrow) arrow.style.transform = `rotate(${endHeading}deg)`;
      return;
    }

    const startTime = performance.now();
    const safeDuration = Math.max(120, durationMs);

    const step = (now: number) => {
      const elapsed = now - startTime;
      const rawT = Math.min(1, elapsed / safeDuration);
      // Gentle ease-out keeps 1s pings feeling fluid without stalling
      const t = 1 - Math.pow(1 - rawT, 2);

      const lat = startLat + (endLat - startLat) * t;
      const lng = startLng + (endLng - startLng) * t;
      const heading = lerpAngle(startHeading, endHeading, t);

      currentPosRef.current = { lat, lng };
      currentHeadingRef.current = heading;

      marker.setLatLng([lat, lng]);
      const arrow = marker
        .getElement()
        ?.querySelector(".flyck-rider-arrow") as HTMLElement | null;
      if (arrow) {
        arrow.style.transform = `rotate(${heading}deg)`;
      }

      if (rawT < 1) {
        rafRef.current = window.requestAnimationFrame(step);
      } else {
        rafRef.current = null;
      }
    };

    rafRef.current = window.requestAnimationFrame(step);

    return () => {
      if (rafRef.current !== null) {
        window.cancelAnimationFrame(rafRef.current);
        rafRef.current = null;
      }
    };
  }, [target.lat, target.lng, targetHeading, durationMs]);

  return (
    <Marker
      ref={markerRef}
      position={initialPos}
      icon={riderIcon}
      zIndexOffset={1000}
    />
  );
}

export function FlyckLiveMap({
  storeLocation,
  customerLocation,
  riderLocation,
  riderHeading,
  route,
  animationDurationMs = 950,
  className = "h-[340px] sm:h-[420px] w-full",
  statusLabel,
}: FlyckLiveMapProps) {
  const [followRider, setFollowRider] = useState(false);

  const initialCenter = useMemo<[number, number]>(
    () => [
      (storeLocation.lat + customerLocation.lat) / 2,
      (storeLocation.lng + customerLocation.lng) / 2,
    ],
    // Intentionally mounted once; ViewportController handles subsequent moves
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [],
  );

  return (
    <div
      className={`relative overflow-hidden rounded-[12px] border border-[var(--border-subtle)] bg-[var(--surface-3)] ${className}`}
    >
      <MapContainer
        center={initialCenter}
        zoom={14}
        scrollWheelZoom={true}
        className="h-full w-full"
      >
        <TileLayer
          url={DARK_TILE_URL}
          attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OSM</a>'
          subdomains="abcd"
          maxZoom={19}
        />

        <MapResizeGuard />

        <ViewportController
          storeLocation={storeLocation}
          customerLocation={customerLocation}
          route={route}
          riderLocation={riderLocation}
          followRider={followRider}
          onUserPan={() => setFollowRider(false)}
        />

        {route?.coordinates?.length ? (
          <>
            <Polyline
              positions={route.coordinates}
              pathOptions={{
                color: "#1C1D20",
                weight: 6,
                opacity: 0.18,
                lineCap: "round",
                lineJoin: "round",
              }}
            />
            <Polyline
              positions={route.coordinates}
              pathOptions={{
                color: route.isFallback ? "#1C1D20" : "#FFC928",
                weight: 3.5,
                opacity: 0.95,
                dashArray: route.isFallback ? "6 8" : undefined,
                lineCap: "round",
                lineJoin: "round",
              }}
            />
          </>
        ) : null}

        <Marker
          position={[storeLocation.lat, storeLocation.lng]}
          icon={STORE_ICON}
        />
        <Marker
          position={[customerLocation.lat, customerLocation.lng]}
          icon={CUSTOMER_ICON}
        />

        {riderLocation ? (
          <AnimatedRiderMarker
            target={riderLocation}
            targetHeading={riderHeading}
            durationMs={animationDurationMs}
          />
        ) : null}
      </MapContainer>

      {/* Top status overlay */}
      {statusLabel ? (
        <div className="pointer-events-none absolute top-3 left-3 z-10 rounded-full border border-[var(--border-subtle)] bg-[var(--surface-glass-sheet)] px-3 py-1 text-xs font-semibold text-[var(--ink-primary)] backdrop-blur-md">
          {statusLabel}
          {route?.isFallback ? " • Approx route" : ""}
        </div>
      ) : null}

      {/* Re-center / follow rider pill */}
      {riderLocation ? (
        <button
          type="button"
          onClick={() => setFollowRider((prev) => !prev)}
          className={`btn-tactile absolute right-3 bottom-7 z-10 rounded-full border px-3 py-1 text-xs font-semibold backdrop-blur-md cursor-pointer ${
            followRider
              ? "border-[var(--accent)] bg-[var(--accent)] text-[var(--accent-ink)]"
              : "border-[var(--border-subtle)] bg-[var(--surface-glass-sheet)] text-[var(--ink-primary)]"
          }`}
        >
          {followRider ? "Following rider" : "Re-center rider"}
        </button>
      ) : null}
    </div>
  );
}


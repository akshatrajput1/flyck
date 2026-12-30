import { useEffect, useMemo, useState } from "react";
import { Bike, Navigation, Radio } from "lucide-react";
import { FlyckLiveMap } from "./FlyckLiveMap";
import { fetchOsrmRoute, formatDistance, formatEta } from "../../lib/osrm";
import type { LatLngPoint, OsrmRoute } from "../../types/tracking";
import type { OrderStatus, RiderLocationEvent } from "../../types/flyck";

interface ActiveOrderMapCardProps {
  orderReference: string;
  orderStatus: OrderStatus;
  storeName: string;
  storeLocation: LatLngPoint;
  customerLocation: LatLngPoint;
  liveRiderPing: RiderLocationEvent | null;
  fallbackDistanceKm?: number;
  fallbackEtaMinutes?: number;
}

export function ActiveOrderMapCard({
  orderReference,
  orderStatus,
  storeName,
  storeLocation,
  customerLocation,
  liveRiderPing,
  fallbackDistanceKm,
  fallbackEtaMinutes,
}: ActiveOrderMapCardProps) {
  const [route, setRoute] = useState<OsrmRoute | null>(null);
  const [routeLoading, setRouteLoading] = useState(true);

  // OSRM route sirf tab fetch hoga jab store ya delivery coordinates change hon
  const storeLat = storeLocation.lat;
  const storeLng = storeLocation.lng;
  const customerLat = customerLocation.lat;
  const customerLng = customerLocation.lng;

  useEffect(() => {
    const ac = new AbortController();
    fetchOsrmRoute(
      { lat: storeLat, lng: storeLng },
      { lat: customerLat, lng: customerLng },
      ac.signal,
    )
      .then((res) => setRoute(res))
      .catch(() => {
        // AbortError ignore; network error pe fetchOsrmRoute straight-line fallback dega
      })
      .finally(() => {
        if (!ac.signal.aborted) setRouteLoading(false);
      });
    return () => ac.abort();
  }, [storeLat, storeLng, customerLat, customerLng]);

  const activePing =
    liveRiderPing?.orderReference === orderReference ? liveRiderPing : null;

  const riderLocation = useMemo<LatLngPoint | null>(() => {
    if (!activePing) return null;
    if (
      !Number.isFinite(activePing.latitude) ||
      !Number.isFinite(activePing.longitude)
    ) {
      return null;
    }
    return { lat: activePing.latitude, lng: activePing.longitude };
  }, [activePing]);

  const isOutForDelivery = orderStatus === "OUT_FOR_DELIVERY";

  const etaLabel = activePing
    ? `${activePing.etaMinutes} min`
    : route
      ? formatEta(route.durationSeconds)
      : fallbackEtaMinutes != null
        ? `${fallbackEtaMinutes} min`
        : "--";

  const distanceLabel = activePing
    ? `${activePing.remainingDistanceKm} km`
    : route
      ? formatDistance(route.distanceMeters)
      : fallbackDistanceKm != null
        ? `${fallbackDistanceKm} km`
        : "--";

  const statusLabel = activePing
    ? `Rider #${activePing.riderId} live`
    : isOutForDelivery
      ? "Rider assigned • Waiting for GPS"
      : orderStatus === "PACKED"
        ? `Packed at ${storeName}`
        : `Preparing at ${storeName}`;

  return (
    <div className="space-y-2.5 pt-1">
      {/* Live telemetry bar */}
      <div className="flex flex-wrap items-center justify-between gap-2 rounded-[12px] bg-[var(--surface-3)] border border-[var(--border-subtle)] px-4 py-2 text-xs tabular-nums">
        <div className="flex items-center gap-2 text-[var(--ink-primary)] min-w-0">
          {activePing ? (
            <Bike className="w-4 h-4 text-[var(--flyck-accent-text)] shrink-0" />
          ) : (
            <Navigation className="w-4 h-4 text-[var(--ink-primary)] shrink-0" />
          )}
          <span className="truncate font-semibold">
            {activePing
              ? `Rider #${activePing.riderId} live at (${activePing.latitude.toFixed(4)}, ${activePing.longitude.toFixed(4)})`
              : statusLabel}
          </span>
        </div>

        <div className="flex items-center gap-2 shrink-0">
          <span className="text-[var(--ink-secondary)] font-medium">
            {distanceLabel} • ETA{" "}
            <span className="text-[var(--ink-primary)] font-bold">{etaLabel}</span>
          </span>
          <span
            className={`inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[10px] font-bold uppercase tracking-wide ${
              activePing
                ? "bg-[var(--accent)] text-[var(--accent-ink)]"
                : routeLoading
                  ? "bg-[var(--surface-2)] text-[var(--ink-secondary)] border border-[var(--border-subtle)]"
                  : "bg-[var(--status-success-soft)] text-[var(--status-success)]"
            }`}
          >
            <Radio className="w-3 h-3" />
            {activePing ? "Live GPS" : routeLoading ? "Routing" : "OSRM Ready"}
          </span>
        </div>
      </div>

      {/* isolate: Leaflet ke internal z-index (400-1000) mobile cart (z-30/40) aur modal ke neeche rahenge */}
      <div className="isolate">
        <FlyckLiveMap
          storeLocation={storeLocation}
          customerLocation={customerLocation}
          riderLocation={riderLocation}
          route={route}
          animationDurationMs={950}
          className="h-[240px] sm:h-[300px] w-full"
          statusLabel={statusLabel}
        />
      </div>
    </div>
  );
}

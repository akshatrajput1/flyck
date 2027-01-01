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
    ? "Your rider is on the way"
    : isOutForDelivery
      ? "Rider assigned, waiting for location"
      : orderStatus === "PACKED"
        ? `Packed at ${storeName}`
        : `Being packed at ${storeName}`;

  return (
    <div className="space-y-3 pt-1">
      <div className="flex flex-wrap items-center justify-between gap-x-4 gap-y-2 rounded-[14px] bg-[var(--surface-3)] px-4 py-3 text-sm">
        <div className="flex min-w-0 items-center gap-2 text-[var(--ink-primary)]">
          {activePing ? (
            <Bike className="h-4 w-4 shrink-0 text-[var(--flyck-accent-text)]" />
          ) : (
            <Navigation className="h-4 w-4 shrink-0 text-[var(--ink-primary)]" />
          )}
          <span className="truncate font-semibold">{statusLabel}</span>
        </div>

        <div className="flex shrink-0 items-center gap-3">
          <span className="num-slashed font-medium text-[var(--ink-secondary)]">
            {distanceLabel} away • arrives in{" "}
            <span className="font-bold text-[var(--ink-primary)]">{etaLabel}</span>
          </span>
          {activePing && (
            <span className="inline-flex items-center gap-1 rounded-full bg-[var(--accent)] px-2.5 py-1 text-xs font-semibold text-[var(--accent-ink)]">
              <Radio className="h-3 w-3" />
              Live
            </span>
          )}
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

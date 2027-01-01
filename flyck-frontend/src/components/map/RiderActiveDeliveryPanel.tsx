import { useEffect, useMemo, useRef, useState } from "react";
import { Navigation, Pause, Play, Radio, RotateCcw } from "lucide-react";
import { FlyckLiveMap } from "./FlyckLiveMap";
import { fetchOsrmRoute, formatDistance, formatEta } from "../../lib/osrm";
import type { LatLngPoint, OsrmRoute } from "../../types/tracking";
import type { OrderStatus } from "../../types/flyck";

const EARTH_RADIUS_M = 6371000;
const TICK_MS = 1000;
const SPEED_OPTIONS = [1, 5, 10] as const;

type SpeedMultiplier = (typeof SPEED_OPTIONS)[number];

interface RiderActiveDeliveryPanelProps {
  orderReference: string;
  orderStatus: OrderStatus;
  storeLocation: LatLngPoint;
  customerLocation: LatLngPoint;
  isSimulating: boolean;
  onToggleSim: (next: boolean) => void;
  onSendPing: (point: LatLngPoint, orderRef: string) => Promise<void>;
  onSimComplete: (orderRef: string) => void;
  onSimError: (err: unknown) => void;
  onManualPingSuccess: () => void;
}

function toRad(deg: number): number {
  return (deg * Math.PI) / 180;
}

function haversineMeters(a: LatLngPoint, b: LatLngPoint): number {
  const dLat = toRad(b.lat - a.lat);
  const dLng = toRad(b.lng - a.lng);
  const sinLat = Math.sin(dLat / 2);
  const sinLng = Math.sin(dLng / 2);
  const h =
    sinLat * sinLat +
    Math.cos(toRad(a.lat)) * Math.cos(toRad(b.lat)) * sinLng * sinLng;
  return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
}

function buildCumulativeDistances(points: LatLngPoint[]): number[] {
  const cumulative = [0];
  for (let i = 1; i < points.length; i++) {
    cumulative.push(
      cumulative[i - 1] + haversineMeters(points[i - 1], points[i]),
    );
  }
  return cumulative;
}

function interpolateAlongPath(
  points: LatLngPoint[],
  cumulative: number[],
  targetDistanceM: number,
): LatLngPoint {
  if (points.length === 0) return { lat: 0, lng: 0 };
  if (points.length === 1 || targetDistanceM <= 0) return points[0];

  const total = cumulative[cumulative.length - 1];
  if (total <= 0 || targetDistanceM >= total) {
    return points[points.length - 1];
  }

  let lo = 0;
  let hi = cumulative.length - 1;
  while (lo + 1 < hi) {
    const mid = (lo + hi) >> 1;
    if (cumulative[mid] <= targetDistanceM) {
      lo = mid;
    } else {
      hi = mid;
    }
  }

  const segStart = cumulative[lo];
  const segLen = cumulative[hi] - segStart;
  const t = segLen > 0 ? (targetDistanceM - segStart) / segLen : 0;

  return {
    lat: Number(
      (points[lo].lat + (points[hi].lat - points[lo].lat) * t).toFixed(6),
    ),
    lng: Number(
      (points[lo].lng + (points[hi].lng - points[lo].lng) * t).toFixed(6),
    ),
  };
}

export function RiderActiveDeliveryPanel({
  orderReference,
  orderStatus,
  storeLocation,
  customerLocation,
  isSimulating,
  onToggleSim,
  onSendPing,
  onSimComplete,
  onSimError,
  onManualPingSuccess,
}: RiderActiveDeliveryPanelProps) {
  const storeLat = storeLocation.lat;
  const storeLng = storeLocation.lng;
  const customerLat = customerLocation.lat;
  const customerLng = customerLocation.lng;

  const [route, setRoute] = useState<OsrmRoute | null>(null);
  const [routeLoading, setRouteLoading] = useState(true);
  const [speedMultiplier, setSpeedMultiplier] = useState<SpeedMultiplier>(10);
  const [traveledMeters, setTraveledMeters] = useState(0);
  const [riderLocation, setRiderLocation] = useState<LatLngPoint | null>(null);
  const [manualSending, setManualSending] = useState(false);

  const distanceTraveledRef = useRef(0);
  const speedRef = useRef<SpeedMultiplier>(10);
  const inFlightRef = useRef(false);

  // Latest callbacks in refs so OTP typing / parent re-renders don't reset the timer
  const onSendPingRef = useRef(onSendPing);
  const onToggleSimRef = useRef(onToggleSim);
  const onSimCompleteRef = useRef(onSimComplete);
  const onSimErrorRef = useRef(onSimError);

  useEffect(() => {
    speedRef.current = speedMultiplier;
  }, [speedMultiplier]);

  useEffect(() => {
    onSendPingRef.current = onSendPing;
    onToggleSimRef.current = onToggleSim;
    onSimCompleteRef.current = onSimComplete;
    onSimErrorRef.current = onSimError;
  }, [onSendPing, onToggleSim, onSimComplete, onSimError]);

  // Fetch OSRM route once per store -> delivery coordinate pair
  useEffect(() => {
    const ac = new AbortController();
    fetchOsrmRoute(
      { lat: storeLat, lng: storeLng },
      { lat: customerLat, lng: customerLng },
      ac.signal,
    )
      .then((res) => setRoute(res))
      .catch(() => {
        // AbortError ignored; fetchOsrmRoute returns fallback on network errors
      })
      .finally(() => {
        if (!ac.signal.aborted) setRouteLoading(false);
      });
    return () => ac.abort();
  }, [storeLat, storeLng, customerLat, customerLng]);

  const pathPoints = useMemo<LatLngPoint[]>(() => {
    const raw = route?.coordinates;
    if (Array.isArray(raw) && raw.length >= 2) {
      return raw.map(([lat, lng]) => ({ lat, lng }));
    }
    return [
      { lat: storeLat, lng: storeLng },
      { lat: customerLat, lng: customerLng },
    ];
  }, [route, storeLat, storeLng, customerLat, customerLng]);

  const cumulativeMeters = useMemo(
    () => buildCumulativeDistances(pathPoints),
    [pathPoints],
  );
  const totalMeters = cumulativeMeters[cumulativeMeters.length - 1] ?? 0;

  const effectiveDurationSec =
    route?.durationSeconds && route.durationSeconds > 0
      ? route.durationSeconds
      : Math.max(10, totalMeters / 7); // ~25 km/h fallback

  const pathPointsRef = useRef(pathPoints);
  const cumulativeRef = useRef(cumulativeMeters);
  const totalMetersRef = useRef(totalMeters);
  const durationRef = useRef(effectiveDurationSec);

  useEffect(() => {
    pathPointsRef.current = pathPoints;
    cumulativeRef.current = cumulativeMeters;
    totalMetersRef.current = totalMeters;
    durationRef.current = effectiveDurationSec;
  }, [pathPoints, cumulativeMeters, totalMeters, effectiveDurationSec]);

  // Self-chaining timeout loop so slow API calls never stack concurrent pings
  useEffect(() => {
    if (!isSimulating || routeLoading) return;

    let cancelled = false;
    let timerId: number | undefined;

    if (
      totalMetersRef.current > 0 &&
      distanceTraveledRef.current >= totalMetersRef.current
    ) {
      distanceTraveledRef.current = 0;
      setTraveledMeters(0);
      setRiderLocation(pathPointsRef.current[0]);
    }

    const runTick = async () => {
      if (cancelled || inFlightRef.current) return;
      inFlightRef.current = true;

      const total = totalMetersRef.current;
      const duration = durationRef.current;
      const stepMeters =
        total > 0
          ? (total / duration) * (TICK_MS / 1000) * speedRef.current
          : 0;
      const nextDist =
        total > 0
          ? Math.min(total, distanceTraveledRef.current + stepMeters)
          : 0;
      const nextPoint =
        total > 0
          ? interpolateAlongPath(
              pathPointsRef.current,
              cumulativeRef.current,
              nextDist,
            )
          : { lat: customerLat, lng: customerLng };

      try {
        await onSendPingRef.current(nextPoint, orderReference);
        if (cancelled) return;

        distanceTraveledRef.current = nextDist;
        setTraveledMeters(nextDist);
        setRiderLocation(nextPoint);

        if (total <= 0 || nextDist >= total) {
          onToggleSimRef.current(false);
          onSimCompleteRef.current(orderReference);
          return;
        }

        timerId = window.setTimeout(() => void runTick(), TICK_MS);
      } catch (err: unknown) {
        if (cancelled) return;
        onSimErrorRef.current(err);
        onToggleSimRef.current(false);
      } finally {
        inFlightRef.current = false;
      }
    };

    void runTick();

    return () => {
      cancelled = true;
      if (timerId !== undefined) window.clearTimeout(timerId);
    };
  }, [isSimulating, routeLoading, orderReference, customerLat, customerLng]);

  const handleManualPing = async () => {
    if (manualSending || inFlightRef.current) return;
    if (isSimulating) onToggleSim(false);

    const total = totalMetersRef.current;
    const nextDist =
      total > 0
        ? Math.min(
            total,
            distanceTraveledRef.current + Math.max(total * 0.1, 150),
          )
        : 0;
    const nextPoint =
      total > 0
        ? interpolateAlongPath(
            pathPointsRef.current,
            cumulativeRef.current,
            nextDist,
          )
        : { lat: customerLat, lng: customerLng };

    setManualSending(true);
    inFlightRef.current = true;
    try {
      await onSendPing(nextPoint, orderReference);
      distanceTraveledRef.current = nextDist;
      setTraveledMeters(nextDist);
      setRiderLocation(nextPoint);
      onManualPingSuccess();
    } catch (err: unknown) {
      onSimError(err);
    } finally {
      inFlightRef.current = false;
      setManualSending(false);
    }
  };

  const handleReset = () => {
    onToggleSim(false);
    distanceTraveledRef.current = 0;
    setTraveledMeters(0);
    setRiderLocation({ lat: storeLat, lng: storeLng });
  };

  const remainingMeters = Math.max(0, totalMeters - traveledMeters);
  const progressPct =
    totalMeters > 0
      ? Math.min(100, Math.round((traveledMeters / totalMeters) * 100))
      : 100;
  const remainingRealSec =
    totalMeters > 0
      ? Math.round((remainingMeters / totalMeters) * effectiveDurationSec)
      : 0;
  const arrived = totalMeters > 0 && traveledMeters >= totalMeters;
  const displayRiderLocation = riderLocation ?? pathPoints[0];

  const statusLabel = isSimulating
    ? `Simulating ${speedMultiplier}× (${progressPct}%)`
    : arrived
      ? "Arrived at drop location"
      : orderStatus === "OUT_FOR_DELIVERY"
        ? "En route to customer"
        : "At dark store • Ready";

  return (
    <div className="rounded-[12px] bg-[var(--surface-3)] border border-[var(--border-subtle)] p-3 space-y-3">
      {/* Telemetry + Simulator Controls */}
      <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
        <div className="flex min-w-0 items-center gap-2">
          <span
            className={`inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[10px] font-bold uppercase tracking-wide shrink-0 ${
              isSimulating
                ? "bg-[var(--accent)] text-[var(--accent-ink)]"
                : arrived
                  ? "bg-[var(--status-success-soft)] text-[var(--status-success)]"
                  : "bg-[var(--surface-2)] text-[var(--ink-secondary)] border border-[var(--border-subtle)]"
            }`}
          >
            <Radio className="w-3 h-3" />
            {isSimulating
              ? `Live ${speedMultiplier}×`
              : routeLoading
                ? "Routing"
                : arrived
                  ? "Arrived"
                  : "OSRM Ready"}
          </span>
          <span className="num-slashed font-semibold text-[var(--ink-primary)] truncate">
            {formatDistance(remainingMeters)} left • ETA{" "}
            {formatEta(remainingRealSec)}
            {isSimulating && remainingRealSec > 0 && (
              <span className="text-[var(--ink-secondary)]">
                {" "}
                (~{Math.max(1, Math.ceil(remainingRealSec / speedMultiplier))}s
                sim)
              </span>
            )}
          </span>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {/* Speed Selector */}
          <div className="inline-flex rounded-full bg-[var(--surface-2)] border border-[var(--border-subtle)] p-0.5">
            {SPEED_OPTIONS.map((spd) => (
              <button
                key={spd}
                type="button"
                aria-label={`Simulation speed ${spd}x`}
                aria-pressed={speedMultiplier === spd}
                onClick={() => setSpeedMultiplier(spd)}
                className={`btn-tactile h-11 min-w-[44px] px-2.5 rounded-full num-slashed text-xs font-bold cursor-pointer transition-colors ${
                  speedMultiplier === spd
                    ? "bg-[var(--ink-primary)] text-[var(--ink-inverse)]"
                    : "text-[var(--ink-secondary)] hover:text-[var(--ink-primary)]"
                }`}
              >
                {spd}×
              </button>
            ))}
          </div>

          <button
            type="button"
            disabled={routeLoading}
            onClick={() => onToggleSim(!isSimulating)}
            className={`btn-tactile inline-flex h-11 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full px-4 text-xs font-bold cursor-pointer disabled:opacity-50 ${
              isSimulating
                ? "bg-[var(--accent)] text-[var(--accent-ink)]"
                : "bg-[var(--ink-primary)] text-[var(--ink-inverse)]"
            }`}
          >
            {isSimulating ? (
              <>
                <Pause className="w-3.5 h-3.5" /> Pause
              </>
            ) : (
              <>
                <Play className="w-3.5 h-3.5" /> Start {speedMultiplier}×
              </>
            )}
          </button>

          <button
            type="button"
            onClick={handleReset}
            aria-label="Reset route simulation"
            className="btn-tactile inline-flex h-11 w-11 shrink-0 items-center justify-center rounded-full bg-[var(--surface-2)] hover:bg-[var(--surface-1)] text-[var(--ink-primary)] border border-[var(--border-subtle)] cursor-pointer"
          >
            <RotateCcw className="w-3.5 h-3.5" />
          </button>

          <button
            type="button"
            disabled={manualSending}
            onClick={() => void handleManualPing()}
            className="btn-tactile inline-flex h-11 shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full bg-[var(--surface-2)] hover:bg-[var(--surface-1)] px-4 text-[var(--ink-primary)] border border-[var(--border-strong)] text-xs font-bold cursor-pointer disabled:opacity-50"
          >
            <Navigation className="w-3.5 h-3.5" /> Ping GPS
          </button>
        </div>
      </div>

      {/* Progress Bar */}
      <div className="h-1.5 rounded-full bg-[var(--border-strong)] overflow-hidden">
        <div
          className="h-full rounded-full bg-[var(--accent)] origin-left transition-transform duration-300"
          style={{ transform: `scaleX(${progressPct / 100})` }}
        />
      </div>

      {orderStatus === "PACKED" && (
        <div className="text-[11px] text-[var(--status-warn)] bg-[var(--status-warn-soft)] border border-[var(--border-subtle)] rounded-[8px] px-3 py-2">
          Confirm store pickup first so the customer transitions to{" "}
          <strong>OUT_FOR_DELIVERY</strong> tracking.
        </div>
      )}

      {/* isolate keeps Leaflet z-index panes under app modals/headers */}
      <div className="isolate">
        <FlyckLiveMap
          storeLocation={storeLocation}
          customerLocation={customerLocation}
          riderLocation={displayRiderLocation}
          route={route}
          animationDurationMs={950}
          className="h-[220px] sm:h-[260px] w-full"
          statusLabel={statusLabel}
        />
      </div>
    </div>
  );
}

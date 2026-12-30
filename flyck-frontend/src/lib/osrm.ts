import type { LatLngPoint, OsrmRoute } from "../types/tracking";

const OSRM_BASE_URL =
  import.meta.env.VITE_OSRM_URL?.replace(/\/$/, "") ||
  "https://router.project-osrm.org";

const EARTH_RADIUS_M = 6_371_000;

export function toRad(deg: number): number {
  return (deg * Math.PI) / 180;
}

export function haversineMeters(a: LatLngPoint, b: LatLngPoint): number {
  const dLat = toRad(b.lat - a.lat);
  const dLng = toRad(b.lng - a.lng);
  const lat1 = toRad(a.lat);
  const lat2 = toRad(b.lat);

  const sinDLat = Math.sin(dLat / 2);
  const sinDLng = Math.sin(dLng / 2);
  const h =
    sinDLat * sinDLat + Math.cos(lat1) * Math.cos(lat2) * sinDLng * sinDLng;
  return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1, Math.sqrt(h)));
}

export function bearingDegrees(from: LatLngPoint, to: LatLngPoint): number {
  const lat1 = toRad(from.lat);
  const lat2 = toRad(to.lat);
  const dLng = toRad(to.lng - from.lng);

  const y = Math.sin(dLng) * Math.cos(lat2);
  const x =
    Math.cos(lat1) * Math.sin(lat2) -
    Math.sin(lat1) * Math.cos(lat2) * Math.cos(dLng);

  return ((Math.atan2(y, x) * 180) / Math.PI + 360) % 360;
}

export function lerpAngle(fromDeg: number, toDeg: number, t: number): number {
  const delta = ((toDeg - fromDeg + 540) % 360) - 180;
  return (fromDeg + delta * t + 360) % 360;
}

function buildCumulativeDistances(coords: [number, number][]): number[] {
  const cumulative: number[] = [0];
  let total = 0;
  for (let i = 1; i < coords.length; i++) {
    total += haversineMeters(
      { lat: coords[i - 1][0], lng: coords[i - 1][1] },
      { lat: coords[i][0], lng: coords[i][1] },
    );
    cumulative.push(total);
  }
  return cumulative;
}

function buildStraightFallback(from: LatLngPoint, to: LatLngPoint): OsrmRoute {
  const steps = 16;
  const coordinates: [number, number][] = [];
  for (let i = 0; i <= steps; i++) {
    const t = i / steps;
    coordinates.push([
      from.lat + (to.lat - from.lat) * t,
      from.lng + (to.lng - from.lng) * t,
    ]);
  }
  const cumulativeDistances = buildCumulativeDistances(coordinates);
  const distanceMeters =
    cumulativeDistances[cumulativeDistances.length - 1] ?? 0;
  // Assume ~24 km/h urban rider average for fallback ETA
  const durationSeconds = Math.max(60, Math.round(distanceMeters / 6.67));
  return {
    coordinates,
    cumulativeDistances,
    distanceMeters,
    durationSeconds,
    isFallback: true,
  };
}

export async function fetchOsrmRoute(
  from: LatLngPoint,
  to: LatLngPoint,
  signal?: AbortSignal,
): Promise<OsrmRoute> {
  // OSRM URL order is lng,lat (opposite of Leaflet!)
  const url =
    `${OSRM_BASE_URL}/route/v1/driving/` +
    `${from.lng},${from.lat};${to.lng},${to.lat}` +
    `?overview=full&geometries=geojson&steps=false`;

  try {
    const res = await fetch(url, { signal });
    if (!res.ok) {
      throw new Error(`OSRM HTTP ${res.status}`);
    }
    const data = (await res.json()) as {
      code?: string;
      routes?: Array<{
        distance: number;
        duration: number;
        geometry: { coordinates: [number, number][] };
      }>;
    };

    const primary = data.routes?.[0];
    if (data.code !== "Ok" || !primary?.geometry?.coordinates?.length) {
      throw new Error("OSRM returned no routes");
    }

    // Flip GeoJSON [lng, lat] -> Leaflet [lat, lng]
    const coordinates: [number, number][] = primary.geometry.coordinates.map(
      ([lng, lat]) => [lat, lng],
    );
    const cumulativeDistances = buildCumulativeDistances(coordinates);
    const totalCalc =
      cumulativeDistances[cumulativeDistances.length - 1] || primary.distance;

    return {
      coordinates,
      cumulativeDistances,
      distanceMeters: primary.distance || totalCalc,
      durationSeconds: primary.duration || Math.round(totalCalc / 6.67),
      isFallback: false,
    };
  } catch (err) {
    if (err instanceof DOMException && err.name === "AbortError") {
      throw err;
    }
    console.warn(
      "[Flyck Map] OSRM unavailable, using straight-line fallback:",
      err,
    );
    return buildStraightFallback(from, to);
  }
}

export function sampleRouteAtProgress(
  route: OsrmRoute,
  rawProgress: number,
): { lat: number; lng: number; heading: number; segmentIndex: number } {
  const { coordinates, cumulativeDistances } = route;
  if (coordinates.length === 0) {
    return { lat: 0, lng: 0, heading: 0, segmentIndex: 0 };
  }
  if (coordinates.length === 1) {
    return {
      lat: coordinates[0][0],
      lng: coordinates[0][1],
      heading: 0,
      segmentIndex: 0,
    };
  }

  const progress = Math.max(0, Math.min(1, rawProgress));
  const totalDist = cumulativeDistances[cumulativeDistances.length - 1];
  const targetDist = totalDist * progress;

  let idx = 1;
  while (
    idx < cumulativeDistances.length - 1 &&
    cumulativeDistances[idx] < targetDist
  ) {
    idx++;
  }

  const prevIdx = idx - 1;
  const segStart = cumulativeDistances[prevIdx];
  const segEnd = cumulativeDistances[idx];
  const segLen = Math.max(1e-6, segEnd - segStart);
  const localT = (targetDist - segStart) / segLen;

  const p0 = coordinates[prevIdx];
  const p1 = coordinates[idx];
  const lat = p0[0] + (p1[0] - p0[0]) * localT;
  const lng = p0[1] + (p1[1] - p0[1]) * localT;
  const heading = bearingDegrees(
    { lat: p0[0], lng: p0[1] },
    { lat: p1[0], lng: p1[1] },
  );

  return { lat, lng, heading, segmentIndex: prevIdx };
}

export function formatEta(seconds: number | null | undefined): string {
  if (seconds == null || !Number.isFinite(seconds)) return "--";
  if (seconds < 60) return "< 1 min";
  const mins = Math.ceil(seconds / 60);
  return `${mins} min`;
}

export function formatDistance(meters: number | null | undefined): string {
  if (meters == null || !Number.isFinite(meters)) return "--";
  if (meters < 1000) return `${Math.round(meters)} m`;
  return `${(meters / 1000).toFixed(1)} km`;
}

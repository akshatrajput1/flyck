export interface LatLngPoint {
  lat: number;
  lng: number;
}

export interface OsrmRoute {
  /** Stored in Leaflet [lat, lng] order */
  coordinates: [number, number][];
  /** Cumulative distance in meters at each coordinate index */
  cumulativeDistances: number[];
  distanceMeters: number;
  durationSeconds: number;
  isFallback: boolean;
}

export interface RiderLocationPing {
  orderId: string | number;
  lat: number;
  lng: number;
  heading?: number;
  speedKmh?: number;
  etaSeconds?: number;
  progress?: number; // 0..1 along route when simulated
  timestamp: string;
}

export const TRACKING_TOPICS = {
  /** Matches the Flyck architecture spec */
  publishRiderPing: (orderId: string | number) => `/app/rider/${orderId}/ping`,
  /** Verify these two against your Spring WebSocket broker / controller */
  orderTracking: (orderId: string | number) =>
    `/topic/order.${orderId}.tracking`,
  riderAssignedOrders: (riderId: string | number) =>
    `/topic/rider.${riderId}.orders`,
} as const;

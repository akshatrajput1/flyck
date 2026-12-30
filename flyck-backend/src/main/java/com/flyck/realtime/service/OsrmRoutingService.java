package com.flyck.realtime.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
public class OsrmRoutingService {

    public record StreetRouteResponse(
            List<double[]> coordinates, // [lat, lng]
            double distanceMeters,
            double durationSeconds,
            boolean fallback
            ) {}

    private final String osrmBaseUrl;
    private final RestClient restClient;
    private final Gson gson = new Gson();

    public OsrmRoutingService(@Value("${flyck.osrm.base-url:https://router.project-osrm.org}") String osrmBaseUrl) {
        this.osrmBaseUrl = osrmBaseUrl.replaceAll("/+$", "");
        this.restClient = RestClient.create();
    }

    public StreetRouteResponse computeRoute(double fromLat, double fromLng, double toLat, double toLng) {
        String url = String.format(java.util.Locale.ROOT,
                "%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=full&geometries=geojson&steps=false",
                osrmBaseUrl, fromLng, fromLat, toLng, toLat);

        try {
            String raw = restClient.get().uri(url).retrieve().body(String.class);
            JsonObject json = gson.fromJson(raw, JsonObject.class);
            if (json != null && "Ok".equals(json.get("code").getAsString())) {
                JsonArray routes = json.getAsJsonArray("routes");
                if (routes != null && !routes.isEmpty()) {
                    JsonObject primary = routes.get(0).getAsJsonObject();
                    JsonArray coords = primary.getAsJsonObject("geometry").getAsJsonArray("coordinates");
                    List<double[]> latLngs = new ArrayList<>(coords.size());
                    for (int i = 0; i < coords.size(); i++) {
                        JsonArray pt = coords.get(i).getAsJsonArray();
                        latLngs.add(new double[]{pt.get(1).getAsDouble(), pt.get(0).getAsDouble()});
                    }
                    return new StreetRouteResponse(
                            latLngs,
                            primary.get("distance").getAsDouble(),
                            primary.get("duration").getAsDouble(),
                            false
                    );
                }
            }
        } catch (Exception ex) {
            log.warn("OSRM routing unreachable ({}), returning straight-line interpolated fallback", ex.getMessage());
        }
        return buildFallbackRoute(fromLat, fromLng, toLat, toLng);
    }

    public StreetRouteResponse buildFallbackRoute(double fromLat, double fromLng, double toLat, double toLng) {
        int steps = 16;
        List<double[]> pts = new ArrayList<>(steps + 1);
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            pts.add(new double[]{
                    fromLat + (toLat - fromLat) * t,
                    fromLng + (toLng - fromLng) * t
            });
        }
        double distMeters = haversineMeters(fromLat, fromLng, toLat, toLng);
        double durationSec = Math.max(60.0, distMeters / 6.67);
        return new StreetRouteResponse(pts, distMeters, durationSec, true);
    }

    private double haversineMeters(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6_371_000.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - Math.max(0.0, Math.min(1.0, a))));
    }
}

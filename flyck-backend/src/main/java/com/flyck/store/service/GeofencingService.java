package com.flyck.store.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.PrecisionModel;
import org.locationtech.jts.io.WKTReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.flyck.store.entity.DarkStore;
import com.flyck.store.repository.DarkStoreRepository;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@RequiredArgsConstructor
@Slf4j
public class GeofencingService {

    private static final GeometryFactory GEOMETRY_FACTORY = new GeometryFactory(new PrecisionModel(), 4326);

    private final JdbcTemplate jdbcTemplate;
    private final DarkStoreRepository storeRepo;

    private volatile boolean postGisEnabled = false;

    @PostConstruct
    void initPostGisIfAvailable() {
        try {
            Boolean hasPostGis = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM pg_available_extensions WHERE name = 'postgis')",
                    Boolean.class);
            if (Boolean.TRUE.equals(hasPostGis)) {
                jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS postgis");
                jdbcTemplate.execute("ALTER TABLE dark_stores ADD COLUMN IF NOT EXISTS service_polygon geometry(Polygon, 4326)");
                postGisEnabled = true;
                syncAllStorePolygons();
                log.info("PostGIS extension active: using ST_Contains spatial geofencing.");
            } else {
                log.info("PostGIS extension not present in Postgres image; using JTS polygon ST_Contains-equivalent fallback.");
            }
        } catch (Exception ex) {
            postGisEnabled = false;
            log.warn("PostGIS check skipped ({}); using JTS polygon geofencing fallback.", ex.getMessage());
        }
    }

    public boolean isPostGisEnabled() {
        return postGisEnabled;
    }

    public void syncStorePolygon(DarkStore store) {
        if (store.getServicePolygonWkt() == null || store.getServicePolygonWkt().isBlank()) {
            store.setServicePolygonWkt(DarkStore.buildPolygonWkt(
                    store.getLatitude(), store.getLongitude(), store.getServiceRadiusKm()));
            storeRepo.save(store);
        }
        if (postGisEnabled && store.getId() != null) {
            try {
                jdbcTemplate.update(
                        "UPDATE dark_stores SET service_polygon = ST_GeomFromText(?, 4326) WHERE id = ?",
                        store.getServicePolygonWkt(), store.getId());
            } catch (Exception ex) {
                log.debug("Unable to update PostGIS geometry for store {}: {}", store.getId(), ex.getMessage());
            }
        }
    }

    public void syncAllStorePolygons() {
        for (DarkStore store : storeRepo.findAll()) {
            syncStorePolygon(store);
        }
    }

    public Optional<DarkStore> findContainingOpenStore(double lat, double lng) {
        if (postGisEnabled) {
            try {
                List<Long> matchedIds = jdbcTemplate.queryForList(
                        """
                        SELECT id FROM dark_stores
                        WHERE active = true AND COALESCE(open, true) = true
                          AND service_polygon IS NOT NULL
                          AND ST_Contains(service_polygon, ST_SetSRID(ST_MakePoint(?, ?), 4326))
                        ORDER BY ST_Distance(service_polygon::geography, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography) ASC
                        LIMIT 1
                        """,
                        Long.class, lng, lat, lng, lat);
                if (!matchedIds.isEmpty()) {
                    return storeRepo.findById(matchedIds.get(0));
                }
            } catch (Exception ex) {
                log.warn("PostGIS ST_Contains failed, falling back to JTS polygon check: {}", ex.getMessage());
            }
        }

        Point point = GEOMETRY_FACTORY.createPoint(new Coordinate(lng, lat));
        WKTReader reader = new WKTReader(GEOMETRY_FACTORY);
        DarkStore best = null;
        double bestDist = Double.MAX_VALUE;

        for (DarkStore store : storeRepo.findByActiveTrue()) {
            if (Boolean.FALSE.equals(store.getOpen())) {
                continue;
            }
            String wkt = store.getServicePolygonWkt();
            if (wkt == null || wkt.isBlank()) {
                wkt = DarkStore.buildPolygonWkt(store.getLatitude(), store.getLongitude(), store.getServiceRadiusKm());
            }
            try {
                Geometry polygon = reader.read(wkt);
                if (polygon.contains(point) || polygon.touches(point)) {
                    double d = haversineKm(lat, lng, store.getLatitude(), store.getLongitude());
                    if (d < bestDist) {
                        bestDist = d;
                        best = store;
                    }
                }
            } catch (Exception ex) {
                double d = haversineKm(lat, lng, store.getLatitude(), store.getLongitude());
                if (d <= store.getServiceRadiusKm() && d < bestDist) {
                    bestDist = d;
                    best = store;
                }
            }
        }
        return Optional.ofNullable(best);
    }

    public boolean isPinInsideStorePolygon(DarkStore store, double lat, double lng) {
        if (postGisEnabled && store.getId() != null) {
            try {
                Boolean inside = jdbcTemplate.queryForObject(
                        """
                        SELECT EXISTS (
                            SELECT 1 FROM dark_stores
                            WHERE id = ? AND service_polygon IS NOT NULL
                              AND ST_Contains(service_polygon, ST_SetSRID(ST_MakePoint(?, ?), 4326))
                        )
                        """,
                        Boolean.class, store.getId(), lng, lat);
                if (Boolean.TRUE.equals(inside)) {
                    return true;
                }
            } catch (Exception ignored) {
                // fallback to JTS
            }
        }
        String wkt = store.getServicePolygonWkt();
        if (wkt == null || wkt.isBlank()) {
            wkt = DarkStore.buildPolygonWkt(store.getLatitude(), store.getLongitude(), store.getServiceRadiusKm());
        }
        try {
            Geometry polygon = new WKTReader(GEOMETRY_FACTORY).read(wkt);
            Point point = GEOMETRY_FACTORY.createPoint(new Coordinate(lng, lat));
            return polygon.contains(point) || polygon.touches(point);
        } catch (Exception ex) {
            return haversineKm(lat, lng, store.getLatitude(), store.getLongitude()) <= store.getServiceRadiusKm();
        }
    }

    public List<double[]> extractPolygonLatLng(DarkStore store) {
        String wkt = store.getServicePolygonWkt();
        if (wkt == null || wkt.isBlank()) {
            wkt = DarkStore.buildPolygonWkt(store.getLatitude(), store.getLongitude(), store.getServiceRadiusKm());
        }
        List<double[]> coords = new ArrayList<>();
        try {
            Geometry geom = new WKTReader(GEOMETRY_FACTORY).read(wkt);
            for (Coordinate c : geom.getCoordinates()) {
                coords.add(new double[]{c.y, c.x});
            }
        } catch (Exception ignored) {
            // empty fallback
        }
        return coords;
    }

    private double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - Math.max(0.0, Math.min(1.0, a))));
    }
}

package com.flyck.common.health;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/health")
@RequiredArgsConstructor
public class HealthController {

    private final JdbcTemplate jdbcTemplate;
    private final RedisConnectionFactory redisConnectionFactory;
    private final Environment environment;

    @Value("${flyck.demo-mode:false}")
    private boolean demoMode;

    @GetMapping
    public ResponseEntity<Map<String, Object>> health() {
        boolean dbUp = false;
        boolean redisUp = false;
        try {
            Integer ok = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            dbUp = ok != null && ok == 1;
        } catch (Exception ignored) {
            dbUp = false;
        }
        try (var conn = redisConnectionFactory.getConnection()) {
            String pong = conn.ping();
            redisUp = "PONG".equalsIgnoreCase(pong);
        } catch (Exception ignored) {
            redisUp = false;
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", (dbUp && redisUp) ? "UP" : "DEGRADED");
        body.put("timestamp", Instant.now().toString());
        body.put("postgres", dbUp ? "UP" : "DOWN");
        body.put("redis", redisUp ? "UP" : "DOWN");
        boolean prod = environment.acceptsProfiles(Profiles.of("prod", "production"));
        body.put("demoPaymentsEnabled", demoMode && !prod);
        return ResponseEntity.status(dbUp ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }
}

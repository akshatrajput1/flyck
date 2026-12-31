package com.flyck.storage;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;

@Service
@ConditionalOnExpression(
        "'${flyck.storage.r2.endpoint:}'.isEmpty() || '${flyck.storage.r2.access-key:}'.isEmpty() || '${flyck.storage.r2.secret-key:}'.isEmpty()"
)
@Slf4j
public class LocalDevMediaStorageService implements MediaStorageService {

    private static final Set<String> ALLOWED_PREFIXES = Set.of(
            "packed-bags/", "delivery-proofs/", "refund-claims/", "refund-videos/", "catalog/"
    );

    private final Path rootDir;
    private String hmacSecret;
    private final String publicBase;
    private final Environment environment;

    public LocalDevMediaStorageService(String localDir, String secret, int port) {
        this(localDir, secret, port, null, null);
    }

    public LocalDevMediaStorageService(
            String localDir, String secret, int port, Environment environment) {
        this(localDir, secret, port, environment, null);
    }

    @Autowired
    public LocalDevMediaStorageService(
            @Value("${flyck.storage.local-dir:./uploads}") String localDir,
            @Value("${flyck.storage.local-signing-secret:}") String secret,
            @Value("${server.port:8080}") int port,
            Environment environment,
            @Value("${flyck.storage.public-base-url:}") String publicBaseUrl) {
        this.rootDir = Path.of(localDir).toAbsolutePath().normalize();
        this.hmacSecret = secret != null ? secret.trim() : "";
        String configuredBase = publicBaseUrl != null ? publicBaseUrl.trim() : "";
        while (configuredBase.endsWith("/")) {
            configuredBase = configuredBase.substring(0, configuredBase.length() - 1);
        }
        this.publicBase = configuredBase.isEmpty()
                ? "http://localhost:" + port + "/api/v1/media"
                : configuredBase;
        this.environment = environment;
    }

    @PostConstruct
    void ensureDir() throws IOException {
        if (hmacSecret.isBlank()) {
            if (environment != null && environment.acceptsProfiles(Profiles.of("dev", "test"))) {
                byte[] buf = new byte[32];
                new SecureRandom().nextBytes(buf);
                hmacSecret = Base64.getEncoder().encodeToString(buf);
                log.warn("MEDIA_SIGNING_SECRET unset in dev/test; generated ephemeral signing key.");
            } else {
                throw new IllegalStateException("flyck.storage.local-signing-secret (MEDIA_SIGNING_SECRET) must be configured");
            }
        }
        Files.createDirectories(rootDir);
        log.info("MediaStorageService using local-dev adapter at {}", rootDir);
    }

    @Override
    public PresignedUploadResponse createPresignedPutUrl(String category, String originalFilename, String contentType) {
        return createScopedPresignedPutUrl(category, null, contentType);
    }

    @Override
    public PresignedUploadResponse createScopedPresignedPutUrl(
            String category, String ownerScope, String contentType) {
        String cleanCt = contentType != null ? contentType.trim().toLowerCase() : "";
        String ext = CONTENT_TYPE_EXTENSIONS.get(cleanCt);
        if (ext == null) {
            throw new IllegalArgumentException("Unsupported media content type: " + contentType);
        }
        String cleanCat = sanitizeSegment(category);
        String cleanScope = ownerScope != null && !ownerScope.isBlank() ? sanitizeSegment(ownerScope) : null;
        String objectKey = cleanScope != null
                ? cleanCat + "/" + cleanScope + "/" + UUID.randomUUID() + ext
                : cleanCat + "/" + UUID.randomUUID() + ext;

        long exp = Instant.now().plusSeconds(600).getEpochSecond();
        String sig = sign("put:" + objectKey + ":" + cleanCt + ":" + exp);
        String uploadUrl = publicBase + "/upload?key=" + urlEnc(objectKey)
                + "&ct=" + urlEnc(cleanCt) + "&exp=" + exp + "&sig=" + urlEnc(sig);
        return new PresignedUploadResponse(objectKey, uploadUrl, resolveReadUrl(objectKey), "LOCAL_DEV");
    }

    public boolean verifyUploadSignature(String objectKey, String contentType, long exp, String sig) {
        if (objectKey == null || contentType == null || sig == null || Instant.now().getEpochSecond() > exp) {
            return false;
        }
        if (!isAllowedObjectKey(objectKey)) {
            return false;
        }
        String expected = sign("put:" + objectKey + ":" + contentType.trim().toLowerCase() + ":" + exp);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                sig.getBytes(StandardCharsets.UTF_8));
    }

    public boolean verifyReadSignature(String objectKey, long exp, String sig) {
        if (objectKey == null || sig == null || Instant.now().getEpochSecond() > exp) {
            return false;
        }
        if (!isAllowedObjectKey(objectKey)) {
            return false;
        }
        String expected = sign("get:" + objectKey + ":" + exp);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                sig.getBytes(StandardCharsets.UTF_8));
    }

    public Path saveObjectBytes(String objectKey, byte[] data) throws IOException {
        if (!isAllowedObjectKey(objectKey)) {
            throw new IllegalArgumentException("Invalid object key category");
        }
        Path target = safeResolve(objectKey);
        Files.createDirectories(target.getParent());
        Files.write(target, data);
        return target;
    }

    @Override
    public byte[] loadObjectBytes(String objectKey) {
        if (!isAllowedObjectKey(objectKey)) {
            throw new IllegalArgumentException("Invalid object key path");
        }
        try {
            Path target = safeResolve(objectKey);
            if (!Files.exists(target)) {
                return new byte[0];
            }
            return Files.readAllBytes(target);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read stored media object");
        }
    }

    @Override
    public String resolveReadUrl(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return null;
        }
        if (!MediaStorageService.isPrivateKey(objectKey)) {
            return publicBase + "/files/" + objectKey;
        }
        long exp = Instant.now().plusSeconds(900).getEpochSecond(); // 15-minute signed read URL
        String sig = sign("get:" + objectKey + ":" + exp);
        return publicBase + "/files/" + objectKey + "?exp=" + exp + "&sig=" + urlEnc(sig);
    }

    public static boolean isAllowedObjectKey(String key) {
        if (key == null || key.isBlank() || key.contains("..") || key.contains("\\") || key.contains("\0")) {
            return false;
        }
        return ALLOWED_PREFIXES.stream().anyMatch(key::startsWith);
    }

    private Path safeResolve(String objectKey) {
        String normalized = objectKey.replace("\\", "/").replaceAll("^/+", "");
        Path resolved = rootDir.resolve(normalized).normalize();
        if (!resolved.startsWith(rootDir)) {
            throw new IllegalArgumentException("Invalid object key path");
        }
        return resolved;
    }

    private String sanitizeSegment(String value) {
        String clean = (value == null ? "misc" : value).replaceAll("[^a-zA-Z0-9_-]", "");
        return clean.isBlank() ? "misc" : clean;
    }

    private String urlEnc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] raw = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign local media URL", ex);
        }
    }
}

package com.flyck.storage;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flyck.storage.MediaStorageService.PresignedUploadResponse;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/media")
@RequiredArgsConstructor
public class MediaController {

    private static final int MAX_UPLOAD_BYTES = 10 * 1024 * 1024; // 10 MB hard cap
    private static final Set<String> ALLOWED_CATEGORIES = Set.of(
            "packed-bags", "delivery-proofs", "refund-claims", "refund-videos", "catalog"
    );
    private static final Set<String> ALLOWED_CONTENT_TYPES = MediaStorageService.CONTENT_TYPE_EXTENSIONS.keySet();

    private final MediaStorageService mediaStorageService;

    public record PresignRequest(
            @NotBlank String category,
            String filename,
            String contentType
            ) {}

    public PresignedUploadResponse createPresignedPut(PresignRequest req) {
        return createPresignedPut(req, null, "CUSTOMER", null);
    }

    @PostMapping("/presign")
    public PresignedUploadResponse createPresignedPut(
            @Valid @RequestBody PresignRequest req,
            @RequestAttribute(value = "userId", required = false) Long userId,
            @RequestAttribute(value = "role", required = false) String role,
            @RequestAttribute(value = "storeId", required = false) Long storeId) {
        String cat = req.category().trim().toLowerCase();
        if (!ALLOWED_CATEGORIES.contains(cat)) {
            throw new IllegalArgumentException("Unsupported upload category: " + req.category());
        }
        String ct = req.contentType() != null ? req.contentType().trim().toLowerCase() : "image/jpeg";
        if (!ALLOWED_CONTENT_TYPES.contains(ct)) {
            throw new IllegalArgumentException("Unsupported media content type: " + ct);
        }

        String ownerScope = null;
        switch (cat) {
            case "catalog" -> {
                if (!"ADMIN".equals(role)) {
                    throw new AccessDeniedException("Only ADMIN can upload catalog media");
                }
            }
            case "packed-bags" -> {
                if (!"PICKER".equals(role) && !"ADMIN".equals(role)) {
                    throw new AccessDeniedException("Only PICKER or ADMIN can upload packed-bag photos");
                }
                ownerScope = storeId != null ? String.valueOf(storeId) : (userId != null ? "u" + userId : "admin");
            }
            case "delivery-proofs" -> {
                if (!"RIDER".equals(role) && !"ADMIN".equals(role)) {
                    throw new AccessDeniedException("Only RIDER or ADMIN can upload delivery proof photos");
                }
                ownerScope = userId != null ? String.valueOf(userId) : "admin";
            }
            case "refund-claims", "refund-videos" -> {
                if (userId == null) {
                    throw new AccessDeniedException("Authentication required for refund media uploads");
                }
                ownerScope = String.valueOf(userId);
            }
            default -> throw new IllegalArgumentException("Unsupported upload category");
        }
        return mediaStorageService.createScopedPresignedPutUrl(cat, ownerScope, ct);
    }

    @PutMapping("/upload")
    public ResponseEntity<?> uploadLocalDev(
            @RequestParam String key,
            @RequestParam(required = false) String ct,
            @RequestParam long exp,
            @RequestParam String sig,
            HttpServletRequest request,
            @RequestBody byte[] payload) throws IOException {
        if (!(mediaStorageService instanceof LocalDevMediaStorageService local)) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "Direct upload endpoint only active in local-dev storage mode"));
        }
        if (payload == null || payload.length == 0 || payload.length > MAX_UPLOAD_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                    .body(Map.of("error", "Upload size must be between 1 byte and 10 MB"));
        }
        String headerCt = request.getContentType() != null
                ? request.getContentType().split(";")[0].trim().toLowerCase()
                : "";
        if (headerCt.isEmpty() || !ALLOWED_CONTENT_TYPES.contains(headerCt)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "A valid image/video Content-Type header is required"));
        }
        String signedCt = (ct != null && !ct.isBlank()) ? ct.trim().toLowerCase() : headerCt;
        if (!signedCt.equals(headerCt)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Content-Type does not match pre-signed upload request"));
        }
        if (!local.verifyUploadSignature(key, signedCt, exp, sig)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "Expired or invalid upload signature"));
        }
        if (!matchesMagicBytes(payload, headerCt)) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "Uploaded file bytes do not match declared content type"));
        }
        local.saveObjectBytes(key, payload);
        return ResponseEntity.ok(Map.of(
                "objectKey", key,
                "publicUrl", local.resolveReadUrl(key),
                "bytes", payload.length
        ));
    }

    @GetMapping("/files/**")
    public ResponseEntity<byte[]> readLocalDevFile(
            @RequestParam(required = false) Long exp,
            @RequestParam(required = false) String sig,
            @RequestAttribute(value = "role", required = false) String role,
            HttpServletRequest request) {
        String uri = request.getRequestURI();
        String marker = "/api/v1/media/files/";
        int idx = uri.indexOf(marker);
        if (idx < 0) {
            return ResponseEntity.notFound().build();
        }
        String rawKey = URLDecoder.decode(uri.substring(idx + marker.length()), StandardCharsets.UTF_8);
        if (!LocalDevMediaStorageService.isAllowedObjectKey(rawKey)) {
            return ResponseEntity.badRequest().build();
        }

        boolean isPrivate = MediaStorageService.isPrivateKey(rawKey);
        if (isPrivate) {
            boolean adminAuthorized = "ADMIN".equals(role);
            boolean sigAuthorized = (mediaStorageService instanceof LocalDevMediaStorageService local)
                    && exp != null && sig != null && local.verifyReadSignature(rawKey, exp, sig);
            if (!adminAuthorized && !sigAuthorized) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
            }
        }

        byte[] bytes = mediaStorageService.loadObjectBytes(rawKey);
        if (bytes.length == 0) {
            return ResponseEntity.notFound().build();
        }
        MediaType type = MediaType.IMAGE_JPEG;
        String lower = rawKey.toLowerCase();
        if (lower.endsWith(".png")) {
            type = MediaType.IMAGE_PNG;
        } else if (lower.endsWith(".webp")) {
            type = MediaType.parseMediaType("image/webp");
        } else if (lower.endsWith(".webm")) {
            type = MediaType.parseMediaType("video/webm");
        } else if (lower.endsWith(".mp4")) {
            type = MediaType.parseMediaType("video/mp4");
        }
        return ResponseEntity.ok()
                .contentType(type)
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Disposition", "inline")
                .cacheControl(isPrivate ? CacheControl.noStore() : CacheControl.noCache())
                .body(bytes);
    }

    private boolean matchesMagicBytes(byte[] data, String contentType) {
        if (data.length < 12) {
            return false;
        }
        return switch (contentType) {
            case "image/jpeg" -> (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF;
            case "image/png" -> (data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G';
            case "image/webp" -> data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                    && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P';
            case "video/webm" -> (data[0] & 0xFF) == 0x1A && (data[1] & 0xFF) == 0x45
                    && (data[2] & 0xFF) == 0xDF && (data[3] & 0xFF) == 0xA3;
            case "video/mp4" -> data[4] == 'f' && data[5] == 't' && data[6] == 'y' && data[7] == 'p';
            default -> false;
        };
    }
}

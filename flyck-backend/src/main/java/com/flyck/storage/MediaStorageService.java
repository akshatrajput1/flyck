package com.flyck.storage;

import java.util.Map;
import java.util.Set;

public interface MediaStorageService {

    Set<String> PRIVATE_CATEGORIES = Set.of(
            "packed-bags", "delivery-proofs", "refund-claims", "refund-videos"
    );

    Map<String, String> CONTENT_TYPE_EXTENSIONS = Map.of(
            "image/jpeg", ".jpg",
            "image/png", ".png",
            "image/webp", ".webp",
            "video/webm", ".webm",
            "video/mp4", ".mp4"
    );

    record PresignedUploadResponse(
            String objectKey,
            String uploadUrl,
            String publicUrl,
            String storageMode
            ) {}

    PresignedUploadResponse createPresignedPutUrl(String category, String originalFilename, String contentType);

    default PresignedUploadResponse createScopedPresignedPutUrl(
            String category, String ownerScope, String contentType) {
        String scopedCat = (ownerScope != null && !ownerScope.isBlank())
                ? category + "/" + ownerScope
                : category;
        String ext = CONTENT_TYPE_EXTENSIONS.getOrDefault(
                contentType != null ? contentType.toLowerCase() : "image/jpeg", ".jpg");
        return createPresignedPutUrl(scopedCat, "upload" + ext, contentType);
    }

    byte[] loadObjectBytes(String objectKey);

    String resolveReadUrl(String objectKey);

    static boolean isPrivateKey(String objectKey) {
        if (objectKey == null) {
            return true;
        }
        String clean = objectKey.replace("\\", "/").replaceAll("^/+", "");
        int slash = clean.indexOf('/');
        String cat = slash > 0 ? clean.substring(0, slash) : clean;
        return PRIVATE_CATEGORIES.contains(cat);
    }
}

package com.flyck.storage;

import java.net.URI;
import java.time.Duration;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Service;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

@Service
@ConditionalOnExpression(
        "!'${flyck.storage.r2.endpoint:}'.isEmpty() && !'${flyck.storage.r2.access-key:}'.isEmpty() && !'${flyck.storage.r2.secret-key:}'.isEmpty()"
)
public class R2MediaStorageService implements MediaStorageService {

    private final S3Client s3Client;
    private final S3Presigner presigner;
    private final String bucket;
    private final String publicBaseUrl;

    public R2MediaStorageService(
            @Value("${flyck.storage.r2.endpoint}") String endpoint,
            @Value("${flyck.storage.r2.access-key}") String accessKey,
            @Value("${flyck.storage.r2.secret-key}") String secretKey,
            @Value("${flyck.storage.r2.bucket:flyck-media}") String bucket,
            @Value("${flyck.storage.r2.public-base-url:}") String publicBaseUrl) {
        this.bucket = bucket;
        this.publicBaseUrl = publicBaseUrl != null ? publicBaseUrl.replaceAll("/+$", "") : "";
        var creds = StaticCredentialsProvider.create(AwsBasicCredentials.create(accessKey, secretKey));
        var uri = URI.create(endpoint);
        this.s3Client = S3Client.builder()
                .endpointOverride(uri)
                .credentialsProvider(creds)
                .region(Region.of("auto"))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
        this.presigner = S3Presigner.builder()
                .endpointOverride(uri)
                .credentialsProvider(creds)
                .region(Region.of("auto"))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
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
        String key = cleanScope != null
                ? cleanCat + "/" + cleanScope + "/" + UUID.randomUUID() + ext
                : cleanCat + "/" + UUID.randomUUID() + ext;

        PutObjectRequest putReq = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(cleanCt)
                .build();
        String uploadUrl = presigner.presignPutObject(PutObjectPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(10))
                .putObjectRequest(putReq)
                .build()).url().toString();
        return new PresignedUploadResponse(key, uploadUrl, resolveReadUrl(key), "CLOUDFLARE_R2");
    }

    @Override
    public byte[] loadObjectBytes(String objectKey) {
        if (!LocalDevMediaStorageService.isAllowedObjectKey(objectKey)) {
            throw new IllegalArgumentException("Invalid object key path");
        }
        ResponseBytes<GetObjectResponse> obj = s3Client.getObjectAsBytes(GetObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .build());
        return obj.asByteArray();
    }

    @Override
    public String resolveReadUrl(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return null;
        }
        // Only catalog assets may use publicBaseUrl; private forensic/delivery/bag media ALWAYS uses short-lived signed URLs
        if (!MediaStorageService.isPrivateKey(objectKey) && !publicBaseUrl.isBlank()) {
            return publicBaseUrl + "/" + objectKey;
        }
        return presigner.presignGetObject(GetObjectPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(15))
                .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(objectKey).build())
                .build()).url().toString();
    }

    private String sanitizeSegment(String value) {
        String clean = (value == null ? "misc" : value).replaceAll("[^a-zA-Z0-9_-]", "");
        return clean.isBlank() ? "misc" : clean;
    }
}

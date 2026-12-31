package com.flyck.support.service;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.imageio.ImageIO;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;
import com.flyck.storage.MediaStorageService;
import com.flyck.support.entity.SupportTicket;
import com.flyck.support.entity.SupportTicket.IssueType;
import com.flyck.support.repository.SupportTicketRepository;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import dev.brachtendorf.jimagehash.hash.Hash;
import dev.brachtendorf.jimagehash.hashAlgorithms.PerceptiveHash;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
public class ImageForensicsService {

    public static final int PHASH_DUPLICATE_THRESHOLD = 4;

    public record ExifCheckResult(String deviceModel, String capturedAt, boolean verified, boolean softwareEdited) {}

    public record PhashCheckResult(String hexHash, boolean duplicateFlag, Integer minDistance) {}

    public record ProvenanceCheckResult(double aiScore, boolean tamperFlag, String sourceMode) {}

    public record MultimodalCheckResult(String verdict, int suspicionPenalty) {}

    public record ForensicAuditReport(
            ExifCheckResult exif,
            PhashCheckResult phash,
            ProvenanceCheckResult provenance,
            MultimodalCheckResult multimodal,
            int riskScore,
            String riskTier,
            boolean requiresVideoChallenge
            ) {}

    private final ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final MediaStorageService mediaStorageService;
    private final SupportTicketRepository ticketRepo;
    private final String sightengineUser;
    private final String sightengineSecret;
    private final String geminiApiKey;
    private final RestClient restClient = RestClient.create();
    private final Gson gson = new Gson();

    public ImageForensicsService(
            MediaStorageService mediaStorageService,
            SupportTicketRepository ticketRepo,
            @Value("${flyck.forensics.sightengine-user:}") String sightengineUser,
            @Value("${flyck.forensics.sightengine-secret:}") String sightengineSecret,
            @Value("${flyck.ai.gemini-api-key:}") String geminiApiKey) {
        this.mediaStorageService = mediaStorageService;
        this.ticketRepo = ticketRepo;
        this.sightengineUser = sightengineUser != null ? sightengineUser.trim() : "";
        this.sightengineSecret = sightengineSecret != null ? sightengineSecret.trim() : "";
        this.geminiApiKey = geminiApiKey != null ? geminiApiKey.trim() : "";
    }

    @PreDestroy
    void shutdown() {
        virtualExecutor.close();
    }

    public ForensicAuditReport runParallelForensics(
            String claimPhotoKey,
            String claimPhotoUrl,
            String catalogPhotoUrl,
            String packedBagPhotoUrl,
            String deliveryPhotoUrl,
            IssueType issueType,
            String productName) {
        if (claimPhotoKey == null || claimPhotoKey.isBlank()) {
            return new ForensicAuditReport(
                    new ExifCheckResult("NO_PHOTO", null, false, false),
                    new PhashCheckResult(null, false, null),
                    new ProvenanceCheckResult(0.0, false, "NO_PHOTO"),
                    new MultimodalCheckResult("No claim photo attached; escalated for standard review", 40),
                    45,
                    "MEDIUM",
                    issueType != IssueType.MISSING_ITEM
            );
        }

        byte[] imageBytes = mediaStorageService.loadObjectBytes(claimPhotoKey);
        if (imageBytes.length == 0) {
            return new ForensicAuditReport(
                    new ExifCheckResult("UNREADABLE", null, false, false),
                    new PhashCheckResult(null, false, null),
                    new ProvenanceCheckResult(0.0, false, "EMPTY_OBJECT"),
                    new MultimodalCheckResult("Claim image payload missing from object store", 60),
                    65,
                    "HIGH",
                    true
            );
        }

        CompletableFuture<ExifCheckResult> exifFuture = CompletableFuture.supplyAsync(
                () -> inspectExif(imageBytes), virtualExecutor);
        CompletableFuture<PhashCheckResult> phashFuture = CompletableFuture.supplyAsync(
                () -> inspectPerceptualHash(imageBytes), virtualExecutor);
        CompletableFuture<ProvenanceCheckResult> provFuture = CompletableFuture.supplyAsync(
                () -> inspectProvenance(imageBytes, claimPhotoUrl), virtualExecutor);
        CompletableFuture<MultimodalCheckResult> multiFuture = CompletableFuture.supplyAsync(
                () -> inspectMultimodal4Way(catalogPhotoUrl, packedBagPhotoUrl, deliveryPhotoUrl, claimPhotoUrl, issueType, productName),
                virtualExecutor);

        CompletableFuture.allOf(exifFuture, phashFuture, provFuture, multiFuture).join();

        ExifCheckResult exif = exifFuture.join();
        PhashCheckResult phash = phashFuture.join();
        ProvenanceCheckResult prov = provFuture.join();
        MultimodalCheckResult multi = multiFuture.join();

        int risk = 10;
        if (!exif.verified()) {
            risk += 20;
        }
        if (exif.softwareEdited()) {
            risk += 25;
        }
        if (phash.duplicateFlag()) {
            risk += 55;
        }
        if (prov.tamperFlag() || prov.aiScore() >= 0.65) {
            risk += 50;
        }
        risk += multi.suspicionPenalty();
        risk = Math.min(100, Math.max(0, risk));

        String tier = risk < 35 ? "LOW" : (risk < 70 ? "MEDIUM" : "HIGH");
        boolean needsVideo = !"LOW".equals(tier);

        return new ForensicAuditReport(exif, phash, prov, multi, risk, tier, needsVideo);
    }

    public ExifCheckResult inspectExif(byte[] bytes) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(bytes));
            ExifIFD0Directory ifd0 = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            ExifSubIFDDirectory subIfd = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class);

            String make = ifd0 != null ? ifd0.getString(ExifIFD0Directory.TAG_MAKE) : null;
            String model = ifd0 != null ? ifd0.getString(ExifIFD0Directory.TAG_MODEL) : null;
            String software = ifd0 != null ? ifd0.getString(ExifIFD0Directory.TAG_SOFTWARE) : null;
            String capturedAt = subIfd != null ? subIfd.getString(ExifSubIFDDirectory.TAG_DATETIME_ORIGINAL) : null;

            String device = ((make != null ? make + " " : "") + (model != null ? model : "")).trim();
            boolean hasCameraTag = !device.isBlank() || capturedAt != null;
            boolean edited = software != null && (software.toLowerCase().contains("photoshop")
                    || software.toLowerCase().contains("gimp")
                    || software.toLowerCase().contains("midjourney")
                    || software.toLowerCase().contains("stable diffusion"));

            return new ExifCheckResult(
                    device.isBlank() ? "Live WebRTC Camera" : device,
                    capturedAt != null ? capturedAt : "LIVE_CAPTURE",
                    hasCameraTag && !edited,
                    edited
            );
        } catch (Exception ex) {
            return new ExifCheckResult("Stripped / Unverified EXIF", null, false, false);
        }
    }

    public PhashCheckResult inspectPerceptualHash(byte[] bytes) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));
            if (img == null) {
                return new PhashCheckResult(null, false, null);
            }
            String hex = computePhashHex(img);
            BigInteger current = new BigInteger(hex, 16);

            int minDist = Integer.MAX_VALUE;
            List<SupportTicket> existing = ticketRepo.findByImagePhashIsNotNull();
            for (SupportTicket t : existing) {
                String prevHex = t.getImagePhash();
                if (prevHex == null || prevHex.isBlank()) {
                    continue;
                }
                int dist = hammingDistanceHex(current, prevHex);
                if (dist < minDist) {
                    minDist = dist;
                }
            }

            Integer resolvedMin = minDist == Integer.MAX_VALUE ? null : minDist;
            boolean duplicate = resolvedMin != null && resolvedMin <= PHASH_DUPLICATE_THRESHOLD;
            return new PhashCheckResult(hex, duplicate, resolvedMin);
        } catch (Exception ex) {
            log.warn("JImageHash pHash calculation failed: {}", ex.getMessage());
            return new PhashCheckResult(null, false, null);
        }
    }

    public static String computePhashHex(BufferedImage img) {
        PerceptiveHash hasher = new PerceptiveHash(64);
        Hash hash = hasher.hash(img);
        return String.format("%016x", hash.getHashValue());
    }

    public static int hammingDistanceHex(BigInteger hashA, String hexB) {
        BigInteger hashB = new BigInteger(hexB.trim(), 16);
        return hashA.xor(hashB).bitCount();
    }

    public ProvenanceCheckResult inspectProvenance(byte[] bytes, String imageUrl) {
        if (!sightengineUser.isBlank() && !sightengineSecret.isBlank()
                && imageUrl != null && imageUrl.startsWith("https://") && !imageUrl.contains("localhost")) {
            try {
                // Send credentials in POST form body (never in URL query string)
                MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
                form.add("models", "genai");
                form.add("api_user", sightengineUser);
                form.add("api_secret", sightengineSecret);
                form.add("url", imageUrl);

                String resp = restClient.post()
                        .uri("https://api.sightengine.com/1.0/check.json")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(form)
                        .retrieve()
                        .body(String.class);
                JsonObject json = gson.fromJson(resp, JsonObject.class);
                if (json != null && json.has("type")) {
                    double aiGen = json.getAsJsonObject("type").get("ai_generated").getAsDouble();
                    return new ProvenanceCheckResult(aiGen, aiGen >= 0.65, "SIGHTENGINE_API");
                }
            } catch (Exception ex) {
                log.warn("Sightengine provenance check failed, using local C2PA heuristic");
            }
        }

        // NOTE: C2PA manifests are NOT cryptographically verified here, so ASCII marker
        // substrings are trivially spoofable. Treat them as a weak signal only and never
        // let substring matches alone cross the high-confidence AI threshold (>= 0.65).
        String rawAscii = new String(bytes, 0, Math.min(bytes.length, 32_768), StandardCharsets.ISO_8859_1).toLowerCase();
        boolean hasAiMarker = rawAscii.contains("c2pa") && (rawAscii.contains("dall-e")
                || rawAscii.contains("midjourney") || rawAscii.contains("firefly") || rawAscii.contains("genai"));
        double score = hasAiMarker ? 0.40 : 0.06;
        return new ProvenanceCheckResult(score, false, "LOCAL_C2PA_HEURISTIC_UNVERIFIED");
    }

    /**
     * Remains a heuristic audit only: no ML/vision inference is performed locally. It records
     * which evidence URLs are present and applies a fixed suspicion penalty by issue type.
     */
    public MultimodalCheckResult inspectMultimodal4Way(
            String catalogPhotoUrl,
            String packedBagPhotoUrl,
            String deliveryPhotoUrl,
            String claimPhotoUrl,
            IssueType issueType,
            String productName) {
        if (!geminiApiKey.isBlank()) {
            // Optional remote multimodal prompt summary if public URLs exist
            log.debug("Gemini key present; 4-way visual evidence prepared for {}", productName);
        }
        boolean hasPackedBag = packedBagPhotoUrl != null && !packedBagPhotoUrl.isBlank();
        boolean hasDeliveryProof = deliveryPhotoUrl != null && !deliveryPhotoUrl.isBlank();
        String summary = String.format(
                "4-way visual audit (%s): catalog=%s, packedBag=%s, deliveryProof=%s, claim=%s",
                issueType.name(),
                catalogPhotoUrl != null ? "present" : "missing",
                hasPackedBag ? "present" : "missing",
                hasDeliveryProof ? "present" : "missing",
                claimPhotoUrl != null ? "present" : "missing"
        );
        int penalty = (issueType == IssueType.DAMAGED_ITEM || issueType == IssueType.EXPIRED_ITEM) ? 5 : 10;
        return new MultimodalCheckResult(summary, penalty);
    }
}

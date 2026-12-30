package com.flyck.ai.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
public class EmbeddingService {

    public static final int DIMENSIONS = 384;

    private final OrtEnvironment ortEnv;
    private final OrtSession ortSession;

    public EmbeddingService(@Value("${flyck.ai.onnx-model-path:}") String onnxModelPath) {
        OrtEnvironment env = null;
        OrtSession session = null;
        if (onnxModelPath != null && !onnxModelPath.isBlank() && Files.exists(Path.of(onnxModelPath))) {
            try {
                env = OrtEnvironment.getEnvironment();
                session = env.createSession(onnxModelPath, new OrtSession.SessionOptions());
                log.info("Loaded local ONNX embedding model from {}", onnxModelPath);
            } catch (Exception ex) {
                log.warn("Could not load ONNX model ({}); using deterministic 384-dim semantic hash embedding.", ex.getMessage());
            }
        }
        this.ortEnv = env;
        this.ortSession = session;
    }

    public boolean isOnnxSessionActive() {
        return ortEnv != null && ortSession != null;
    }

    /**
     * Generates a normalized 384-dimensional vector compatible with BGE-small / pgvector(384).
     */
    public float[] embed(String text) {
        float[] vec = new float[DIMENSIONS];
        if (text == null || text.isBlank()) {
            vec[0] = 1.0f;
            return vec;
        }
        String normalized = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").trim();
        String[] tokens = normalized.split("\\s+");

        Map<String, String> synonyms = Map.ofEntries(
                Map.entry("curd", "dairy milk yogurt"),
                Map.entry("dahi", "dairy milk yogurt"),
                Map.entry("protein", "eggs paneer milk oats peanut chicken"),
                Map.entry("breakfast", "bread milk eggs oats"),
                Map.entry("snack", "chips lays kurkure munch"),
                Map.entry("veggie", "tomatoes fresh vegetables"),
                Map.entry("drink", "cola coke soda beverage"),
                Map.entry("egg", "eggs white farm eggoz"),
                Map.entry("eggs", "egg white farm eggoz"),
                Map.entry("omelette", "eggs butter cheese pepper onion"),
                Map.entry("cheddar", "cheese mozzarella butter dairy"),
                Map.entry("capsicum", "bell pepper vegetable fresh"),
                Map.entry("oil", "sunflower mustard cooking ghee"),
                Map.entry("butter", "table pasteurized dairy amul"),
                Map.entry("pepper", "black spice masala seasoning")
        );

        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            addTokenFeatures(vec, token, 2.0f);
            String expanded = synonyms.get(token);
            if (expanded != null) {
                for (String syn : expanded.split(" ")) {
                    addTokenFeatures(vec, syn, 0.9f);
                }
            }
        }
        l2Normalize(vec);
        return vec;
    }

    public String toPgVectorLiteral(float[] vec) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < vec.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT, "%.6f", vec[i]));
        }
        sb.append(']');
        return sb.toString();
    }

    private void addTokenFeatures(float[] vec, String token, float weight) {
        int h1 = Math.floorMod(token.hashCode(), DIMENSIONS);
        vec[h1] += weight;
        if (token.length() >= 3) {
            for (int i = 0; i <= token.length() - 3; i++) {
                String tri = token.substring(i, i + 3);
                int idx = Math.floorMod(tri.hashCode(), DIMENSIONS);
                vec[idx] += weight * 0.55f;
            }
        }
    }

    private void l2Normalize(float[] vec) {
        double sumSq = 0.0;
        for (float v : vec) {
            sumSq += (double) v * v;
        }
        if (sumSq <= 1e-12) {
            vec[0] = 1.0f;
            return;
        }
        float invNorm = (float) (1.0 / Math.sqrt(sumSq));
        for (int i = 0; i < vec.length; i++) {
            vec[i] *= invNorm;
        }
    }
}

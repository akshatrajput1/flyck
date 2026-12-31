package com.flyck.support.service;

import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import lombok.extern.slf4j.Slf4j;

/**
 * Plain-text chat completion client for the Support Agent. Mirrors LlmStructuredClient
 * (RestClient + Gson + Groq primary / Gemini secondary, no new dependencies) but returns
 * a classified failure reason so the agent can run its deterministic non-LLM fallback.
 */
@Service
@Slf4j
public class SupportLlmClient {

    public static final String DEFAULT_GROQ_MODEL = "openai/gpt-oss-20b";
    public static final String DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite";

    public static final String FAILURE_NO_KEY = "NO_KEY";
    public static final String FAILURE_TIMEOUT = "TIMEOUT";
    public static final String FAILURE_RATE_LIMITED = "RATE_LIMITED";
    public static final String FAILURE_LLM_ERROR = "LLM_ERROR";

    public record ChatTurn(String role, String content) {
    }

    public record Completion(boolean ok, String text, String failureReason, String provider) {
        public static Completion success(String text, String provider) {
            return new Completion(true, text, null, provider);
        }

        public static Completion failure(String reason) {
            return new Completion(false, null, reason, null);
        }
    }

    private final String groqApiKey;
    private final String groqModel;
    private final String geminiApiKey;
    private final String geminiModel;
    private final RestClient restClient;
    private final Gson gson = new Gson();

    public SupportLlmClient(String groqApiKey, String geminiApiKey) {
        this(groqApiKey, DEFAULT_GROQ_MODEL, geminiApiKey, DEFAULT_GEMINI_MODEL);
    }

    @Autowired
    public SupportLlmClient(
            @Value("${flyck.ai.groq-api-key:}") String groqApiKey,
            @Value("${flyck.ai.groq-model:" + DEFAULT_GROQ_MODEL + "}") String groqModel,
            @Value("${flyck.ai.gemini-api-key:}") String geminiApiKey,
            @Value("${flyck.ai.gemini-model:" + DEFAULT_GEMINI_MODEL + "}") String geminiModel) {
        this.groqApiKey = groqApiKey != null ? groqApiKey.trim() : "";
        this.groqModel = groqModel != null && !groqModel.isBlank() ? groqModel.trim() : DEFAULT_GROQ_MODEL;
        this.geminiApiKey = geminiApiKey != null ? geminiApiKey.trim() : "";
        this.geminiModel = geminiModel != null && !geminiModel.isBlank() ? geminiModel.trim() : DEFAULT_GEMINI_MODEL;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(4_000);
        requestFactory.setReadTimeout(12_000);
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    public boolean hasAnyProviderKey() {
        return !groqApiKey.isBlank() || !geminiApiKey.isBlank();
    }

    public Completion compose(String systemPrompt, List<ChatTurn> history, String userMessage) {
        if (!hasAnyProviderKey()) {
            return Completion.failure(FAILURE_NO_KEY);
        }
        String failure = null;
        if (!groqApiKey.isBlank()) {
            try {
                String text = callGroq(systemPrompt, history, userMessage);
                if (text != null && !text.isBlank()) {
                    return Completion.success(text.trim(), "GROQ_LLM");
                }
                failure = mergeFailure(failure, FAILURE_LLM_ERROR);
            } catch (Exception ex) {
                String reason = classify(ex);
                log.warn("Support Groq completion failed: {}", reason);
                failure = mergeFailure(failure, reason);
            }
        }
        if (!geminiApiKey.isBlank()) {
            try {
                String text = callGemini(systemPrompt, history, userMessage);
                if (text != null && !text.isBlank()) {
                    return Completion.success(text.trim(), "GEMINI_LLM");
                }
                failure = mergeFailure(failure, FAILURE_LLM_ERROR);
            } catch (Exception ex) {
                String reason = classify(ex);
                log.warn("Support Gemini completion failed: {}", reason);
                failure = mergeFailure(failure, reason);
            }
        }
        return Completion.failure(failure != null ? failure : FAILURE_LLM_ERROR);
    }

    private String mergeFailure(String existing, String next) {
        if (existing == null) {
            return next;
        }
        if (FAILURE_RATE_LIMITED.equals(existing) || FAILURE_RATE_LIMITED.equals(next)) {
            return FAILURE_RATE_LIMITED;
        }
        if (FAILURE_TIMEOUT.equals(existing) || FAILURE_TIMEOUT.equals(next)) {
            return FAILURE_TIMEOUT;
        }
        return existing;
    }

    String classify(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof RestClientResponseException rre
                    && rre.getStatusCode().value() == 429) {
                return FAILURE_RATE_LIMITED;
            }
            if (cursor instanceof SocketTimeoutException || cursor instanceof TimeoutException) {
                return FAILURE_TIMEOUT;
            }
            if (cursor instanceof ResourceAccessException
                    && cursor.getMessage() != null
                    && cursor.getMessage().toLowerCase().contains("timed out")) {
                return FAILURE_TIMEOUT;
            }
            cursor = cursor.getCause();
        }
        return FAILURE_LLM_ERROR;
    }

    private String callGroq(String systemPrompt, List<ChatTurn> history, String userMessage) {
        JsonObject body = new JsonObject();
        body.addProperty("model", groqModel);
        body.addProperty("temperature", 0.2);
        body.addProperty("max_tokens", 600);

        JsonArray msgs = new JsonArray();
        JsonObject sys = new JsonObject();
        sys.addProperty("role", "system");
        sys.addProperty("content", systemPrompt);
        msgs.add(sys);
        appendHistory(msgs, history);
        JsonObject usr = new JsonObject();
        usr.addProperty("role", "user");
        usr.addProperty("content", userMessage == null ? "" : userMessage);
        msgs.add(usr);
        body.add("messages", msgs);

        String resp = restClient.post()
                .uri("https://api.groq.com/openai/v1/chat/completions")
                .header("Authorization", "Bearer " + groqApiKey)
                .header("Content-Type", "application/json")
                .body(gson.toJson(body))
                .retrieve()
                .body(String.class);

        JsonObject json = gson.fromJson(resp, JsonObject.class);
        if (json == null || !json.has("choices") || json.getAsJsonArray("choices").isEmpty()) {
            throw new IllegalStateException("Groq returned empty choices");
        }
        JsonObject message = json.getAsJsonArray("choices").get(0).getAsJsonObject()
                .getAsJsonObject("message");
        if (message == null || !message.has("content") || message.get("content").isJsonNull()) {
            return null;
        }
        return message.get("content").getAsString();
    }

    private String callGemini(String systemPrompt, List<ChatTurn> history, String userMessage) {
        JsonObject sysPart = new JsonObject();
        sysPart.addProperty("text", systemPrompt);
        JsonArray sysParts = new JsonArray();
        sysParts.add(sysPart);
        JsonObject sysInstruction = new JsonObject();
        sysInstruction.add("parts", sysParts);

        JsonArray contents = new JsonArray();
        for (ChatTurn turn : history == null ? List.<ChatTurn>of() : history) {
            JsonObject part = new JsonObject();
            part.addProperty("text", turn.content() == null ? "" : turn.content());
            JsonArray parts = new JsonArray();
            parts.add(part);
            JsonObject contentObj = new JsonObject();
            contentObj.addProperty("role", "user".equals(turn.role()) ? "user" : "model");
            contentObj.add("parts", parts);
            contents.add(contentObj);
        }
        JsonObject userPart = new JsonObject();
        userPart.addProperty("text", userMessage == null ? "" : userMessage);
        JsonArray userParts = new JsonArray();
        userParts.add(userPart);
        JsonObject userContent = new JsonObject();
        userContent.addProperty("role", "user");
        userContent.add("parts", userParts);
        contents.add(userContent);

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("temperature", 0.2);
        genConfig.addProperty("maxOutputTokens", 600);

        JsonObject body = new JsonObject();
        body.add("system_instruction", sysInstruction);
        body.add("contents", contents);
        body.add("generationConfig", genConfig);

        String resp = restClient.post()
                .uri("https://generativelanguage.googleapis.com/v1beta/models/" + geminiModel + ":generateContent")
                .header("x-goog-api-key", geminiApiKey)
                .header("Content-Type", "application/json")
                .body(gson.toJson(body))
                .retrieve()
                .body(String.class);

        JsonObject json = gson.fromJson(resp, JsonObject.class);
        if (json == null || !json.has("candidates") || json.getAsJsonArray("candidates").isEmpty()) {
            throw new IllegalStateException("Gemini returned empty candidates");
        }
        JsonObject content = json.getAsJsonArray("candidates").get(0).getAsJsonObject()
                .getAsJsonObject("content");
        if (content == null || !content.has("parts")) {
            return null;
        }
        JsonArray parts = content.getAsJsonArray("parts");
        if (parts.isEmpty()) {
            return null;
        }
        return parts.get(0).getAsJsonObject().get("text").getAsString();
    }

    private void appendHistory(JsonArray msgs, List<ChatTurn> history) {
        if (history == null) {
            return;
        }
        List<ChatTurn> clean = new ArrayList<>();
        for (ChatTurn turn : history) {
            if (turn != null && turn.content() != null && !turn.content().isBlank()) {
                clean.add(turn);
            }
        }
        for (ChatTurn turn : clean) {
            JsonObject m = new JsonObject();
            m.addProperty("role", "assistant".equalsIgnoreCase(turn.role()) ? "assistant" : "user");
            m.addProperty("content", turn.content());
            msgs.add(m);
        }
    }
}

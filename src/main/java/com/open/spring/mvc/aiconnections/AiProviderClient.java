package com.open.spring.mvc.aiconnections;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class AiProviderClient {
    private static final Logger logger = LoggerFactory.getLogger(AiProviderClient.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final String FALLBACK_GEMINI_RUBRIC_URL =
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent";
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final String geminiUrl;
    private final String groqModel;
    private final String geminiModelsUrl;
    private final String groqModelsUrl;
    private final String groqChatUrl;

    @Autowired
    public AiProviderClient(ObjectMapper mapper,
            @Value("${gemini.api.url:https://generativelanguage.googleapis.com/v1beta/models/gemini-flash-latest:generateContent}") String geminiUrl,
            @Value("${groq.grading-model:${GROQ_GRADING_MODEL:llama-3.1-8b-instant}}") String groqModel,
            @Value("${groq.api.url:${GROQ_SERVER:https://api.groq.com/openai/v1/chat/completions}}") String groqChatUrl) {
        this(mapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(), geminiUrl,
            groqModel, "https://generativelanguage.googleapis.com/v1beta/models", null, groqChatUrl);
    }
    AiProviderClient(ObjectMapper mapper, HttpClient http, String geminiUrl, String groqModel,
            String geminiModelsUrl, String groqBaseUrl) {
        this(mapper, http, geminiUrl, groqModel, geminiModelsUrl,
            groqBaseUrl + "/models", groqBaseUrl + "/chat/completions");
    }
    AiProviderClient(ObjectMapper mapper, HttpClient http, String geminiUrl, String groqModel,
            String geminiModelsUrl, String groqModelsUrl, String groqChatUrl) {
        this.mapper = mapper;
        this.http = http;
        this.geminiUrl = endpoint(AiProvider.gemini, geminiUrl);
        this.geminiModelsUrl = geminiModelsUrl;
        this.groqModel = groqModel;
        this.groqChatUrl = endpoint(AiProvider.groq, groqChatUrl);
        this.groqModelsUrl = groqModelsUrl == null && !this.groqChatUrl.isBlank()
                ? URI.create(this.groqChatUrl).resolve("../models").toString() : groqModelsUrl;
    }

    private static String endpoint(AiProvider provider, String url) {
        if (url == null || url.isBlank()) return "";
        if (AiHouseSettingsRepository.isHttpUrl(url)) return url.trim();
        logger.warn("Invalid AI endpoint; skipping provider={}", provider);
        return "";
    }

    public boolean isConfigured(AiProvider provider) {
        return provider == AiProvider.gemini ? !geminiUrl.isBlank()
            : !groqChatUrl.isBlank() && groqModel != null && !groqModel.isBlank();
    }
    public void validate(AiProvider provider, String key) {
        if (!isConfigured(provider)) throw new AiConnectionException(503, "AI_MODEL_UNCONFIGURED",
            "This provider's grading model is not configured. Contact support.");
        try {
            String url = provider == AiProvider.gemini ? geminiModelsUrl : groqModelsUrl;
            JsonNode body = send(provider, key, url, null, TIMEOUT);
            if (!body.path(provider == AiProvider.gemini ? "models" : "data").isArray()) {
                throw new AiProviderFailure(false, "Provider returned an invalid key-validation response.");
            }
        } catch (AiProviderFailure e) {
            throw new AiConnectionException(422, "AI_KEY_VALIDATION_FAILED",
                "Unable to verify this key. Check the key, permissions, and provider availability; the previous key was not changed.");
        }
    }
    public String generate(AiProvider provider, String key, AiPrompt prompt) {
        if (!isConfigured(provider)) throw new AiProviderFailure(true, "AI provider model is not configured.");
        if (provider == AiProvider.groq) {
            return AiAnswer.chatText(send(provider, key, groqChatUrl, groqBody(prompt), prompt.timeout()));
        }
        Map<String, Object> body = geminiBody(prompt);
        boolean rubric = prompt.kind() == AiPrompt.Kind.RUBRIC;
        try {
            return geminiAnswer(send(provider, key, geminiUrl, body, prompt.timeout()));
        } catch (AiProviderFailure e) {
            if (!rubric || !e.isOperational() || e.getHttpStatus() != 404
                    || !geminiUrl.startsWith("https://generativelanguage.googleapis.com/")
                    || FALLBACK_GEMINI_RUBRIC_URL.equals(geminiUrl)) throw e;
            logger.warn("Gemini rubric model returned HTTP 404; trying the alternate Gemini model");
            return geminiAnswer(send(provider, key, FALLBACK_GEMINI_RUBRIC_URL, body, prompt.timeout()));
        }
    }

    private Map<String, Object> groqBody(AiPrompt prompt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", groqModel);
        if (prompt.temperature() != null) body.put("temperature", prompt.temperature());
        if (prompt.json()) body.put("response_format", Map.of("type", "json_object"));
        String instruction = prompt.instruction();
        if (prompt.kind() == AiPrompt.Kind.GRADING) {
            GroqOutputBudget budget = GroqOutputBudget.forHackCount(prompt.hackCount());
            if (!budget.fits()) throw new AiProviderFailure(true, "Required grading output exceeds the Groq output budget.");
            body.put("max_completion_tokens", budget.maxCompletionTokens());
            if (budget.compact()) {
                instruction = "Use compact JSON without indentation. Keep feedback to one brief sentence. "
                        + "Preserve every required field and per-hack score; do not change rubric criteria or omit scores to save space.";
            }
        } else if (prompt.kind() == AiPrompt.Kind.RUBRIC) {
            body.put("max_completion_tokens", GroqOutputBudget.CEILING);
        }
        body.put("messages", prompt.messages(instruction));
        return body;
    }

    private Map<String, Object> geminiBody(AiPrompt prompt) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (!prompt.instruction().isBlank()) {
            body.put("systemInstruction", Map.of("parts", List.of(Map.of("text", prompt.instruction()))));
        }
        List<Map<String, Object>> contents = new ArrayList<>();
        for (AiPrompt.Turn turn : prompt.history()) {
            contents.add(Map.of("role", turn.assistant() ? "model" : "user", "parts", List.of(Map.of("text", turn.text()))));
        }
        contents.add(Map.of("role", "user", "parts", List.of(Map.of("text", prompt.text()))));
        body.put("contents", contents);
        Map<String, Object> config = new LinkedHashMap<>();
        if (prompt.temperature() != null) config.put("temperature", prompt.temperature());
        if (prompt.json()) config.put("responseMimeType", "application/json");
        if (!prompt.responseSchema().isEmpty()) config.put("responseSchema", prompt.responseSchema());
        if (!config.isEmpty()) body.put("generationConfig", config);
        return body;
    }

    private String geminiAnswer(JsonNode response) {
        JsonNode candidate = response.path("candidates").path(0);
        String reason = candidate.path("finishReason").asText();
        if (response.path("promptFeedback").has("blockReason")
                || List.of("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII").contains(reason)) {
            throw new AiProviderFailure(false, "The AI provider declined the request.");
        }
        if ("MAX_TOKENS".equals(reason)) {
            throw new AiProviderFailure(true, "Gemini reached its output limit; incomplete result discarded.");
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode part : candidate.path("content").path("parts")) {
            if (!part.path("thought").asBoolean(false) && part.path("text").isTextual()) text.append(part.path("text").asText());
        }
        if (text.toString().isBlank()) throw invalidOutput();
        return text.toString();
    }
    private JsonNode send(AiProvider provider, String key, String url, Map<String, Object> body, Duration timeout) {
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Accept", "application/json")
                .header(provider == AiProvider.gemini ? "x-goog-api-key" : "Authorization",
                    provider == AiProvider.gemini ? key : "Bearer " + key);
            if (body == null) request.GET();
            else request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw AiProviderFailure.httpError(mapper, status, response.body(), provider == AiProvider.gemini);
            }
            try {
                JsonNode result = mapper.readTree(response.body());
                if (result == null || !result.isObject()) throw invalidOutput();
                return result;
            }
            catch (IOException e) { throw invalidOutput(); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AiProviderFailure(false, "The AI request was interrupted.");
        } catch (IOException e) {
            throw new AiProviderFailure(true, "AI provider timed out or could not be reached.");
        } catch (IllegalArgumentException e) {
            throw new AiProviderFailure(true, "AI provider configuration or credential is invalid.");
        }
    }
    private AiProviderFailure invalidOutput() {
        return new AiProviderFailure.InvalidAnswer("The AI provider returned an invalid response.");
    }
}

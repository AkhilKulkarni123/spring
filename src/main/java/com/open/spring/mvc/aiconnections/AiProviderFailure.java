package com.open.spring.mvc.aiconnections;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Contains only application-owned messages, never a provider body, URL, or key. */
public class AiProviderFailure extends RuntimeException {
    private final boolean operational;
    private final int httpStatus;
    public AiProviderFailure(boolean operational, String message) {
        this(operational, message, 0);
    }
    public AiProviderFailure(boolean operational, String message, int httpStatus) {
        super(message); this.operational = operational; this.httpStatus = httpStatus;
    }
    public boolean isOperational() { return operational; }
    public int getHttpStatus() { return httpStatus; }

    /** The model answered, but did not satisfy the caller's output contract. */
    public static final class InvalidAnswer extends AiProviderFailure {
        public InvalidAnswer(String message) {
            super(true, message);
        }
    }

    /** A request format problem, distinct from both explicit policy refusals and capacity limits. */
    static final class RejectedRequest extends AiProviderFailure {
        RejectedRequest(int status, boolean unsupportedFormat) {
            super(unsupportedFormat, "AI provider rejected the request (HTTP " + status + ").", status);
        }
    }

    /** A provider limit (including depleted credits) can be retried elsewhere; a refusal cannot. */
    static AiProviderFailure httpError(ObjectMapper mapper, int status, String body, boolean gemini) {
        boolean operational = switch (status) {
            case 401, 402, 403, 404, 408, 413, 429 -> true;
            default -> status >= 500;
        };
        boolean unsupportedFormat = false;
        if (body != null && !body.isBlank()) {
            try {
                JsonNode error = mapper.readTree(body).path("error");
                String code = error.path("code").asText().toLowerCase(Locale.ROOT);
                String type = error.path("type").asText().toLowerCase(Locale.ROOT);
                String message = (error.isTextual() ? error.asText() : error.path("message").asText()).toLowerCase(Locale.ROOT);
                List<String> refusals = List.of("content_policy_violation", "content_filter", "safety");
                if (refusals.contains(code) || refusals.contains(type)
                        || message.contains("content policy") || message.contains("safety policy")) {
                    return new AiProviderFailure(false, "The AI provider declined the request.", status);
                }
                if (status == 400 || status == 422) {
                    unsupportedFormat = message.contains("response_format") || message.contains("response schema")
                            || message.contains("response_schema") || message.contains("responseschema")
                            || message.contains("json mode") || message.contains("json_object");
                    List<String> limits = List.of("context_length_exceeded", "context_window_exceeded",
                            "input_too_long", "request_too_large", "invalid_api_key", "api_key_invalid",
                            "model_not_found", "model_decommissioned", "json_validate_failed", "unsupported_model");
                    operational = limits.contains(code) || limits.contains(type) || message.contains("context length")
                            || message.contains("context window") || message.contains("context size")
                            || message.contains("too many tokens") || message.contains("maximum number of tokens")
                            || message.contains("token limit") || message.contains("input is too long")
                            || message.contains("too complex") || message.contains("request too large")
                            || message.contains("api key") || message.contains("model is not supported")
                            || message.contains("model not found");
                }
                // Gemini sometimes uses 400 rather than 401 for an invalid API key.
                if (gemini && status == 400) {
                    for (JsonNode detail : error.path("details")) {
                        if ("API_KEY_INVALID".equals(detail.path("reason").asText())) operational = true;
                    }
                }
            } catch (IOException ignored) {
                // Non-JSON error pages still have an HTTP status. Never log the provider body.
            }
        }
        if (!operational && (status == 400 || status == 422)) return new RejectedRequest(status, unsupportedFormat);
        return new AiProviderFailure(operational, "AI provider request failed (HTTP " + status + ").", status);
    }
}

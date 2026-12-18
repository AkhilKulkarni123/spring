package com.open.spring.mvc.aiconnections;

import java.util.Locale;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Reads provider answers without including their contents in error messages. */
public final class AiAnswer {
    private static final Pattern THINK_BLOCK = Pattern.compile("(?is)<think>.*?(?:</think>|\\z)");

    private AiAnswer() {}

    /** Groq and the house server both return OpenAI-compatible chat completions. */
    static String chatText(JsonNode response) {
        JsonNode choice = response.path("choices").path(0);
        JsonNode message = choice.path("message");
        if ("content_filter".equals(choice.path("finish_reason").asText())
                || !message.path("refusal").asText("").isBlank()) {
            throw new AiProviderFailure(false, "The AI provider declined the request.");
        }
        if ("length".equals(choice.path("finish_reason").asText())) {
            throw new AiProviderFailure(true, "The AI reached its output limit; incomplete result discarded.");
        }
        // Ignore reasoning_content and Qwen-style thinking, which can contain JSON of its own.
        String content = message.path("content").textValue();
        String text = THINK_BLOCK.matcher(content == null ? "" : content).replaceAll("");
        int end = text.toLowerCase(Locale.ROOT).lastIndexOf("</think>");
        if (end >= 0) text = text.substring(end + "</think>".length());
        if (text.isBlank()) throw new AiProviderFailure.InvalidAnswer("The AI provider returned an empty answer.");
        return text.trim();
    }

    /** Read a single JSON object even when a model wraps it in prose or a code fence. */
    public static JsonNode jsonObject(ObjectMapper mapper, String text) {
        int first = text == null ? -1 : text.indexOf('{');
        int last = text == null ? -1 : text.lastIndexOf('}');
        if (first < 0 || last <= first) throw invalidJson();
        try {
            return mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(text.substring(first, last + 1));
        } catch (JsonProcessingException e) {
            throw invalidJson();
        }
    }

    private static AiProviderFailure.InvalidAnswer invalidJson() {
        return new AiProviderFailure.InvalidAnswer("The AI returned an invalid JSON object.");
    }
}

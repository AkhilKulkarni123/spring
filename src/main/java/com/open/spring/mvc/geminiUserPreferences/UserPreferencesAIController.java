package com.open.spring.mvc.geminiUserPreferences;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.aiconnections.AiAnswer;
import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiPrompt;
import com.open.spring.mvc.aiconnections.AiProviderFailure;
import com.open.spring.mvc.userPreferences.AiThemeValidator;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/upai")
@RequiredArgsConstructor
public class UserPreferencesAIController {

    private final AiGradingRouter router;
    private final ObjectMapper mapper;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ThemeRequest {
        // The free-form description of the user's theme preferences
        private String prompt;
    }

    // POST - Generate a site theme recommendation from a user's preferences
    // Endpoint: POST /api/upai  (frontend posts to this root path)
    @PostMapping("")
    public ResponseEntity<?> gradeTheme(@RequestBody ThemeRequest request) {
        String prompt = request.getPrompt();
        if (prompt == null || prompt.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Missing prompt"));
        }

        String fullPrompt = String.format("""
                You are a design assistant that recommends a website theme based on a user's free-form preferences.
                The user may provide adjectives like \"modern\", \"playful\", \"professional\", preferred colors, shades, tones, tints, hues, and any other hints.
                Produce a single JSON object — and ONLY the JSON object — with the following keys:
                - backgroundColor: a hex color like \"#RRGGBB\" for the page background.
                - buttonColor: a hex color for primary buttons.
                - selectionColor: a hex color for selection/highlight states.
                - textColor: a hex color for primary text.
                - fontFamily: one of [\"inter\", \"open sans\", \"roboto\", \"lato\", \"montserrat\", \"georgia serif\", \"source code pro\"]
                - suggestions: a very short string (1-2 sentences) describing why these choices fit the user's request.

                Use HEX color codes. If a color family is requested (e.g., \"pastel blues\"), pick a representative HEX.
                Keep the JSON compact (no extra explanation). If you cannot decide between two fonts, pick the most suitable one from the allowed list.

                User preferences: %s
            """, prompt.replace("\"", "\\\"").replace("\n", " "));

        JsonNode theme;
        try {
            theme = router.generateForCurrentUser(AiPrompt.text(fullPrompt), this::readTheme);
        } catch (AiProviderFailure e) {
            if (e.getHttpStatus() == 429) {
                return ResponseEntity.status(429).body(Map.of("error", "Gemini quota exceeded. Please try again later."));
            }
            return ResponseEntity.status(500).body(Map.of("error", "Internal server error: " + e.getMessage()));
        }
        return ResponseEntity.ok(Map.of("status", "success", "prompt", prompt, "response", theme));
    }

    private JsonNode readTheme(String text) {
        return AiAnswer.jsonObject(mapper, text);
    }
}

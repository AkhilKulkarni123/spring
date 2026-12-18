package com.open.spring.mvc.geminiChatbotTest;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiPrompt;
import com.open.spring.mvc.aiconnections.AiProviderFailure;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@RestController
@RequestMapping("/api/chatbot")
@RequiredArgsConstructor
public class GeminiChatTestController {

    private final AiGradingRouter router;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ChatRequest {
        private String userId;
        private String message;
    }

    // Test API from web browser
    @GetMapping("/hello")
    public ResponseEntity<String> sayHello() {
        return ResponseEntity.ok("Hello from GET endpoint of GeminiChatBot!");
    }

    @PostMapping("/chat")
    public ResponseEntity<?> chat(@RequestBody(required = false) ChatRequest request) {
        if (request == null || request.getUserId() == null || request.getMessage() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Missing userId or message"));
        }
        String prompt = String.format("Respond conversationally to the user message: \"%s\"", request.getMessage());
        try {
            return ResponseEntity.ok(Map.of("response", router.generateForCurrentUser(AiPrompt.text(prompt))));
        } catch (AiProviderFailure e) {
            if (e.getHttpStatus() == 429) {
                return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                        .body(Map.of("error", "Gemini quota exceeded. Please try again later."));
            }
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("error", "Internal server error: " + e.getMessage()));
        }
    }
}

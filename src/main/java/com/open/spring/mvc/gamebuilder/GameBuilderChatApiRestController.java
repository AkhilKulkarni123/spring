package com.open.spring.mvc.gamebuilder;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.toolchain.ToolchainChatApiRestController;
import com.open.spring.mvc.toolchain.ToolchainChatExceptionTooSoon;

/**
 * The GameBuilder workbench's Build Helper: a signed-in student asks about the
 * game they are building and the AI answers using a summary of their workbench.
 * Nothing is saved; the page keeps the conversation.
 */
@RestController
@RequestMapping("/api/gamebuilder/chat")
public class GameBuilderChatApiRestController {
    /**
     * DTO for a student's question to the Build Helper.
     *
     * @param question what the student typed
     * @param workbench what the student is building, as the page sees it
     * @param history the last few turns of this chat, oldest first (role "student" or "helper")
     */
    public record ChatRequestRecord(String question, WorkbenchRecord workbench,
            List<ToolchainChatApiRestController.TurnRecord> history) {
    }

    /**
     * DTO for the student's workbench.
     *
     * @param gameType the selected game type, e.g. "RPG" or "Racing"
     * @param gameName the name the student gave the game
     * @param setup one line per configured piece (player, each NPC, each barrier, other settings)
     * @param problems what the builder says is wrong with the settings, if anything
     * @param lastMessage the workbench's latest status message
     * @param lastMessageIsError whether that message was an error
     * @param tutorialStep the guided tour step being shown, if the tour is open
     * @param codeState "empty", "generated" (matches the last Push) or "edited" (changed by hand)
     * @param code the GAME_RUNNER source, possibly cut short by the page
     * @param runError the last error from running the game, if any
     */
    public record WorkbenchRecord(
            String gameType,
            String gameName,
            List<String> setup,
            List<String> problems,
            String lastMessage,
            Boolean lastMessageIsError,
            String tutorialStep,
            String codeState,
            String code,
            String runError) {
    }

    private final GameBuilderChatService chatService;

    public GameBuilderChatApiRestController(GameBuilderChatService chatService) {
        this.chatService = chatService;
    }

    /**
     * Answers a student's question about their game.
     *
     * POST /api/gamebuilder/chat
     * Body: {"question": "...", "workbench": {...}, "history": [...]}
     *
     * @param user the signed-in student
     * @param body the question, workbench summary and recent turns
     * @return 200 with {"answer": ...}, 401 when signed out, 400 for an invalid question,
     *         429 during the cooldown, or 503 when no AI provider can answer
     */
    @PostMapping
    public ResponseEntity<?> ask(
            @AuthenticationPrincipal UserDetails user,
            @RequestBody(required = false) ChatRequestRecord body) {
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Sign in to use the build helper."));
        }
        try {
            return ResponseEntity.ok(Map.of("answer", chatService.ask(user.getUsername(), body)));
        } catch (ToolchainChatExceptionTooSoon error) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(error.getRetryAfterSeconds()))
                    .body(Map.of("error", error.getMessage(), "retryAfterSeconds", error.getRetryAfterSeconds()));
        } catch (IllegalArgumentException error) {
            return ResponseEntity.badRequest().body(Map.of("error", error.getMessage()));
        } catch (IllegalStateException error) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", error.getMessage()));
        }
    }
}

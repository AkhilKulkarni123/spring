package com.open.spring.mvc.geminiFRQgrading;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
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

@RestController
@RequestMapping("/api/gemini-frq")
@RequiredArgsConstructor
public class GeminiController {

    private static final Pattern GRADE = Pattern.compile("(?i)\\bGrade:\\s*\\(?(\\d*\\.\\d+|\\d+)\\)?\\s*/\\s*1(?:\\.0+)?(?![.\\d])");
    private final GeminiRepository geminiRepository;
    private final AiGradingRouter router;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class GradeRequest {
        private String question;
        private String answer;
    }

    // POST - Grade a student's answer
    @PostMapping("/grade")
    @PreAuthorize("hasAnyAuthority('ROLE_USER', 'ROLE_ADMIN', 'ROLE_TEACHER', 'ROLE_STUDENT')")
    public ResponseEntity<?> grade(@RequestBody GradeRequest request) {
        String question = request.getQuestion();
        String answer = request.getAnswer();
        if (question == null || answer == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "Missing question or answer"));
        }

        String prompt = String.format("""
                You are an expert tutor grading a student's answer to a free-response question.
                Your task is to:
                1. Determine a grade for the student's response based on the following 0.55-1.0 scale, where 0.55 is the lowest, 0.9 is really good, and 1.0 is immaculate (don't often hand out grades higher than 0.92):
                   - 5: The answer addresses all parts of the question and is detailed and comprehensive.
                   - 4: The answer is correct and addresses most parts of the question.
                   - 3: The answer is correct but may be incomplete or lack detail.
                   - 2: The answer has significant inaccuracies or is incomplete.
                   - 1: The answer is incorrect or does not address the question.
                   Write the grade like this: "Grade: (0.55-1.0)/1.0"
                2. Provide detailed, constructive feedback explaining the grade.
                3. Offer very short suggestions on what the user could improve on.
                The question is: %s
                The student's response is: %s
                Format your final output with a clear heading for the grade and feedback. Also, do not use HTML or markdown formatting in your response, just simple text.
            """, question, answer);

        String feedback;
        try {
            feedback = router.generateForCurrentUser(AiPrompt.text(prompt), text -> {
                var match = GRADE.matcher(text);
                if (match.find() && !text.substring(match.end()).isBlank()) {
                    return text;
                }
                throw new AiProviderFailure.InvalidAnswer("The AI returned an incomplete grade or feedback.");
            });
        } catch (AiProviderFailure e) {
            if (e.getHttpStatus() == 429) {
                return ResponseEntity.status(429).body(Map.of("error", "Gemini quota exceeded. Please try again later."));
            }
            return ResponseEntity.status(500).body(Map.of("error", "Internal server error: " + e.getMessage()));
        }
        Gemini record = new Gemini(question, answer);
        record.setGradingResult(feedback);
        Gemini saved = geminiRepository.save(record);

        // Older clients read the Gemini-shaped candidates array regardless of the answering provider.
        return ResponseEntity.ok(Map.of(
                "status", "success",
                "id", saved.getId(),
                "question", saved.getQuestion(),
                "answer", saved.getAnswer(),
                "gradingResult", saved.getGradingResult(),
                "createdAt", saved.getCreatedAt(),
                "feedback", feedback,
                "candidates", List.of(Map.of("content", Map.of("parts", List.of(Map.of("text", feedback)))))));
    }

    // GET - Fetch all grading results (no user filtering)
    @GetMapping("/grades")
    public ResponseEntity<?> getGrades() {
        List<Gemini> results = geminiRepository.findAll();
        return ResponseEntity.ok(Map.of(
            "count", results.size(),
            "results", results
        ));
    }

}

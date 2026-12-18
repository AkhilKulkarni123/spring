package com.open.spring.mvc.assignments;

import java.util.Optional;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.aiconnections.AiAnswer;
import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiPrompt;
import com.open.spring.mvc.aiconnections.AiProviderFailure;
import com.open.spring.mvc.person.Person;

/**
 * Asks the AI whether two submissions were copied, through the same AiGradingRouter path as grading:
 * the requesting teacher's keys, then OCS Intelligence, then the school's keys. Only the
 * two normalized texts are sent, never a name. A reply that isn't the expected JSON gives no
 * verdict rather than an error, so one bad answer doesn't stop a scan.
 */
@Component
class SimilarityAiJudge {

    /** The AI's answer for a pair. */
    record Verdict(boolean similar, int score, String reason) {
    }

    // Per text: two long submissions must fit in the model's context with room for the answer.
    static final int MAX_PROMPT_CHARS = 8000;
    static final int MAX_REASON_CHARS = 400;

    private final AiGradingRouter router;
    private final ObjectMapper mapper;

    SimilarityAiJudge(AiGradingRouter router, ObjectMapper mapper) {
        this.router = router;
        this.mapper = mapper;
    }

    /**
     * The verdict, or empty when the reply could not be read.
     *
     * @param teacher the authenticated initiator of the scan
     * @throws AiProviderFailure when no AI route answered
     */
    Optional<Verdict> judge(Person teacher, String textA, String textB) {
        try {
            return router.generate(AiPrompt.json(prompt(textA, textB)), teacher, text -> {
                Optional<Verdict> verdict = parse(text);
                if (verdict.isEmpty()) throw new AiProviderFailure.InvalidAnswer("Invalid similarity verdict.");
                return verdict;
            });
        } catch (AiProviderFailure.InvalidAnswer e) {
            return Optional.empty();
        }
    }

    static String prompt(String textA, String textB) {
        return """
                You compare two students' submissions to the same programming assignment for a teacher.
                Both students started from the same lesson, so shared starter code, given method names and
                the assignment's own wording are expected and are not evidence. Judge only the parts each
                student wrote: matching unusual logic, identical mistakes, the same variable names in the
                same order, or text that is the same apart from renaming. Comments and letter case were
                removed before you saw them.

                Reply with only this JSON object and nothing else:
                {"similar": true or false, "score": 0-100, "reason": "at most two sentences"}
                score is how likely it is that one was copied from the other or both from one source.

                Submission A:
                <<<
                %s
                >>>

                Submission B:
                <<<
                %s
                >>>
                """.formatted(cap(textA), cap(textB));
    }

    /** Reads {"similar": boolean, "score": 0-100, "reason": text}; anything else is empty. */
    Optional<Verdict> parse(String reply) {
        JsonNode json;
        try {
            json = AiAnswer.jsonObject(mapper, reply);
        } catch (AiProviderFailure.InvalidAnswer e) {
            return Optional.empty();
        }
        if (!json.path("similar").isBoolean()) {
            return Optional.empty();
        }
        JsonNode score = json.path("score");
        Integer value = score.isIntegralNumber() || (score.isNumber() && score.asDouble() == Math.rint(score.asDouble()))
                ? Integer.valueOf(score.asInt())
                : score.isTextual() && score.asText().trim().matches("\\d{1,3}") ? Integer.valueOf(score.asText().trim())
                : null;
        if (value == null || value < 0 || value > 100 || !json.path("reason").isTextual()) {
            return Optional.empty();
        }
        String reason = json.path("reason").asText().trim();
        if (reason.length() > MAX_REASON_CHARS) {
            reason = reason.substring(0, MAX_REASON_CHARS);
        }
        return Optional.of(new Verdict(json.path("similar").asBoolean(), value, reason));
    }

    private static String cap(String text) {
        String value = text == null ? "" : text;
        return value.length() > MAX_PROMPT_CHARS ? value.substring(0, MAX_PROMPT_CHARS) + "\n[cut]" : value;
    }
}

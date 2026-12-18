package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.aiconnections.AiProvider;
import com.open.spring.mvc.aiconnections.AiTestProvider;
import com.open.spring.mvc.person.Person;

/** Reading the AI's verdict defensively, with no network. */
class SimilarityAiJudgeTest {

    private final AiTestProvider provider = new AiTestProvider();
    private final SimilarityAiJudge judge = new SimilarityAiJudge(provider.router, new ObjectMapper());

    @Test
    void asksThroughTheGradingRouterForTheTeacher() {
        Person teacher = AssignmentCreatorFixtures.teacher(3L, "teacher");
        provider.reply("{\"similar\": true, \"score\": 87, \"reason\": \"Same helper and the same off-by-one.\"}");
        assertEquals(Optional.of(new SimilarityAiJudge.Verdict(true, 87, "Same helper and the same off-by-one.")),
                judge.judge(teacher, "code a", "code b"));
        verify(provider.connections).credential(3L, AiProvider.gemini);
        String prompt = provider.prompt().text();
        assertTrue(prompt.contains("code a") && prompt.contains("code b"));
    }

    @Test
    void anInvalidVerdictAfterFallbackSkipsJustThatPair() {
        provider.reply("not a verdict");
        assertTrue(judge.judge(null, "code a", "code b").isEmpty());
    }

    @Test
    void findsTheObjectInsideFencesOrProse() {
        assertEquals(Optional.of(new SimilarityAiJudge.Verdict(false, 10, "Different approaches.")),
                judge.parse("Sure!\n```json\n{\"similar\":false,\"score\":10.0,\"reason\":\"Different approaches.\"}\n```"));
        assertEquals(62, judge.parse("{\"similar\":true,\"score\":\"62\",\"reason\":\"x\"}").orElseThrow().score());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", "not json", "{", "{\"similar\":\"yes\",\"score\":50,\"reason\":\"x\"}",
        "{\"similar\":true,\"reason\":\"x\"}", "{\"similar\":true,\"score\":101,\"reason\":\"x\"}",
        "{\"similar\":true,\"score\":-1,\"reason\":\"x\"}", "{\"similar\":true,\"score\":50.5,\"reason\":\"x\"}",
        "{\"similar\":true,\"score\":50}", "{\"similar\":true,\"score\":50,\"reason\":7}", "[1,2]"
    })
    void malformedRepliesGiveNoVerdict(String reply) {
        assertTrue(judge.parse(reply).isEmpty());
    }

    @Test
    void longReasonsAreCut() {
        String reason = "x".repeat(1000);
        assertEquals(SimilarityAiJudge.MAX_REASON_CHARS,
                judge.parse("{\"similar\":true,\"score\":90,\"reason\":\"" + reason + "\"}").orElseThrow().reason().length());
    }

    @Test
    void longTextsAreCutInThePrompt() {
        String prompt = SimilarityAiJudge.prompt("a".repeat(20000), "b");
        assertFalse(prompt.contains("a".repeat(SimilarityAiJudge.MAX_PROMPT_CHARS + 1)));
        assertTrue(prompt.contains("[cut]"));
    }
}

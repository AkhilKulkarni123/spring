package com.open.spring.mvc.lessonbuilder;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.aiconnections.AiProvider;
import com.open.spring.mvc.aiconnections.AiTestProvider;
import com.open.spring.mvc.aiconnections.AiProviderFailure;
import com.open.spring.mvc.aiconnections.AiRequestGuard;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LessonAiApiControllerTest {
    private final AiTestProvider provider = new AiTestProvider();
    private final PersonJpaRepository people = mock(PersonJpaRepository.class);
    private final LessonAiApiController controller = new LessonAiApiController(provider.router, mock(AiRequestGuard.class), people);
    private final Person alice = mock(Person.class);
    private final UserDetails aliceLogin = User.withUsername("alice").password("x").build();
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final ObjectMapper mapper = new ObjectMapper();

    LessonAiApiControllerTest() {
        when(people.findByUid("alice")).thenReturn(alice);
        when(alice.getId()).thenReturn(7L);
    }

    private JsonNode json(String text) {
        try {
            return mapper.readTree(text);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static final String CELL = """
        {"mode":"cell","question":"why does it fail?","lesson":{"title":"Loops","language":"python"},
         "cell":{"number":4,"kind":"code","language":"python","section":"For loops",
                 "text":"%%python\\n# CODE_RUNNER: Count to 3\\nfor i in range(3)\\n    print(i)"}}""";

    private Object post(String body) {
        return post(aliceLogin, body);
    }

    private Object post(UserDetails login, String body) {
        var response = controller.hint(login, json(body), request);
        return response.getStatusCode().value() == 200 ? response.getBody() : response.getStatusCode().value();
    }

    @Test void aCellQuestionGoesThroughThePersonsAiRouteAndReturnsTheHint() {
        provider.reply("```json\n{\"hint\":\"Line 3 needs a colon:\\n```python\\nfor i in range(3):\\n```\"}\n```");
        Map<?, ?> reply = (Map<?, ?>) post(CELL);
        assertEquals("Line 3 needs a colon:\n```python\nfor i in range(3):\n```", reply.get("hint"));
        verify(provider.connections).credential(7L, AiProvider.gemini);
        String prompt = provider.prompt().text();
        assertTrue(prompt.contains("\"why does it fail?\"")
            && prompt.contains("Cell 4 is a code runner cell in python")
            && prompt.contains("CODE_RUNNER comment line must stay")
            && prompt.contains("Always help with syntax")
            && prompt.contains("Never write a whole cell"));
    }

    @Test void aLongCodeBlockIsTakenOutSoTheHintDoesNotHandOverTheAnswer() {
        provider.reply("""
            {"hint":"Try this:\\n~~~python\\na = 1\\nb = 2\\nc = 3\\nprint(a + b + c)\\n~~~\\nWhat does it print?"}""");
        String hint = (String) ((Map<?, ?>) post(CELL)).get("hint");
        assertFalse(hint.contains("print(a + b + c)"));
        assertTrue(hint.contains(LessonAiApiController.CODE_REMOVED));
        assertTrue(hint.endsWith("What does it print?"));
    }

    @Test void theReviewNumbersEveryCellAndCutsALongLesson() {
        String longText = "x".repeat(LessonAiApiController.MAX_LESSON);
        provider.reply("{\"hint\":\"- Cell 2: ...\"}");
        post("""
            {"mode":"review","lesson":{"title":"Loops","language":"python"},
             "cells":[{"number":1,"kind":"front-matter","text":"title: Loops"},
                      {"number":2,"kind":"mcq","language":"","text":"short"},
                      {"number":3,"kind":"markdown","text":"%s"}]}""".formatted(longText));
        String prompt = provider.prompt().text();
        assertTrue(prompt.contains("[Cell 1: front matter]")
            && prompt.contains("[Cell 2: multiple-choice question]")
            && !prompt.contains(longText)
            && prompt.contains("The rest of the lesson was cut to fit")
            && prompt.contains("at most six changes"));
    }

    @Test void logLinesAreTaggedAsLessonHelp() {
        when(provider.client.generate(any(), any(), any())).thenAnswer(call -> {
            assertEquals("lesson-ai:7", MDC.get("aiSubmissionId"));
            return "{\"hint\":\"ok\"}";
        });
        post(CELL);
        assertNull(MDC.get("aiSubmissionId"));
    }

    @Test void badRequestsAreRefusedBeforeTheAiIsAsked() {
        assertEquals(401, post(null, CELL));
        assertEquals(400, post("{\"mode\":\"essay\"}"));
        assertEquals(400, post("{\"mode\":\"cell\",\"question\":\"\",\"cell\":{}}"));
        assertEquals(400, post("{\"mode\":\"cell\",\"question\":\"" + "q".repeat(501) + "\",\"cell\":{}}"));
        assertEquals(400, post("{\"mode\":\"cell\",\"question\":\"q\",\"cell\":{\"text\":\"" + "c".repeat(6001) + "\"}}"));
        assertEquals(400, post("{\"mode\":\"review\",\"cells\":[]}"));
        verifyNoInteractions(provider.client, provider.connections);
    }

    @Test void aiFailuresBecomeMessagesTheAuthorCanActOn() {
        provider.fail(new AiProviderFailure(true, "down"));
        assertEquals(503, post(CELL));
        provider.fail(new AiProviderFailure(false, "no"));
        assertEquals(422, post(CELL));
        provider.reply("not json");
        assertEquals(502, post(CELL));
        provider.reply("{\"hint\":\"\"}");
        assertEquals(502, post(CELL));
    }

    @Test void eachPersonGetsThirtyHintsAnHour() {
        provider.reply("{\"hint\":\"ok\"}");
        for (int i = 0; i < LessonAiApiController.PER_HOUR; i++) assertInstanceOf(Map.class, post(CELL));
        assertEquals(429, post(CELL));
    }
}

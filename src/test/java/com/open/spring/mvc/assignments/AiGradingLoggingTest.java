package com.open.spring.mvc.assignments;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.S3uploads.FileHandler;
import com.open.spring.mvc.aiconnections.*;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import java.util.Map;
import java.util.Optional;
import static com.open.spring.mvc.assignments.AssignmentCreatorFixtures.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiGradingLoggingTest {
    @Test void exhaustionExplainsSkippedProvidersAtWarnWithoutPublishingCredentialsOrWork() {
        var client = mock(AiProviderClient.class);
        var connections = mock(AiConnectionService.class);
        when(client.isConfigured(any())).thenReturn(true);
        when(connections.credential(1, AiProvider.gemini)).thenReturn(Optional.of("PRIVATE_KEY"));
        when(client.generate(any(), any(), any()))
            .thenThrow(new AiProviderFailure(true, "PRIVATE_ERROR", 402));
        var router = new AiGradingRouter(connections, client, "PRIVATE_KEY", "PRIVATE_GROQ");
        try (var logs = new Capture(AiGradingRouter.class)) {
            logs.logger.setLevel(Level.WARN);
            assertThrows(AiProviderFailure.class, () -> router.generate(AiPrompt.grading("PRIVATE_WORK", 9), student(1L, "alice")));
            String output = logs.output();
            assertTrue(output.contains("AI route task=grading mode=live result=exhausted"));
            assertTrue(output.contains("personal/gemini:http_402("));
            assertTrue(output.contains("personal/groq:key_missing, house:model_unconfigured"));
            assertTrue(output.contains("system/gemini:duplicate_credential"));
            assertTrue(output.contains("system/groq:output_budget_exceeded"));
            assertFalse(output.contains("PRIVATE_"));
        }
    }

    @Test void providerDiagnosticsExposeStatusAndSourceNotKeysPromptsOrExceptionMessages() {
        var client = mock(AiProviderClient.class); var connections = mock(AiConnectionService.class);
        var author = student(1L, "alice");
        when(client.isConfigured(any())).thenReturn(true);
        when(connections.credential(1, AiProvider.gemini)).thenReturn(Optional.of("PRIVATE_KEY"));
        when(connections.credential(1, AiProvider.groq)).thenReturn(Optional.empty());
        var prompt = AiPrompt.grading("PRIVATE_PROMPT", 0);
        when(client.generate(AiProvider.gemini, "PRIVATE_KEY", prompt))
            .thenThrow(new AiProviderFailure(true, "PRIVATE_PROVIDER_ERROR", 429));
        when(client.generate(AiProvider.gemini, "system-key", prompt)).thenReturn("PRIVATE_RESPONSE");
        try (var logs = new Capture(AiGradingRouter.class)) {
            var router = new AiGradingRouter(connections, client, "system-key", "");
            assertEquals("PRIVATE_RESPONSE", router.generate(prompt, author));
            assertEquals(1, logs.appender.list.size());
            assertEquals(Level.WARN, logs.appender.list.getFirst().getLevel());
            String output = logs.output();
            assertTrue(output.contains("result=served by=system/gemini"));
            assertTrue(output.contains("path=[personal/gemini:http_429("));
            assertTrue(output.contains("personal/groq:key_missing, house:model_unconfigured, system/gemini:ok("));
            assertFalse(output.contains("PRIVATE_")); assertFalse(output.contains("system-key"));
        }
    }

    @Test void firstProviderAnsweringLogsOneInfoLineNamingIt() {
        var provider = new AiTestProvider();
        provider.reply("answer");
        MDC.put("aiSubmissionId", "1930");
        try (var logs = new Capture(AiGradingRouter.class)) {
            assertEquals("answer", provider.router.generate(AiPrompt.grading("prompt", 0), null));
            assertEquals(1, logs.appender.list.size());
            assertEquals(Level.INFO, logs.appender.list.getFirst().getLevel());
            assertTrue(logs.output().startsWith("AI route task=grading submission=1930 mode=system result=served by=system/gemini"));
            assertTrue(logs.output().contains("path=[house:model_unconfigured, system/gemini:ok("));
        } finally { MDC.remove("aiSubmissionId"); }
    }

    @Test void refusalLogsStoppedAtWarn() {
        var provider = new AiTestProvider();
        provider.fail(new AiProviderFailure(false, "PRIVATE_REFUSAL", 403));
        try (var logs = new Capture(AiGradingRouter.class)) {
            assertThrows(AiProviderFailure.class, () -> provider.router.generate(AiPrompt.text("prompt"), null));
            assertEquals(Level.WARN, logs.appender.list.getFirst().getLevel());
            assertTrue(logs.output().contains("result=stopped"));
            assertTrue(logs.output().contains("system/gemini:http_403("));
            assertFalse(logs.output().contains("PRIVATE_"));
        }
    }
    @Test void invalidOutputExplainsRejectedFieldsWithoutLoggingStudentContent() throws Exception {
        var provider = new AiTestProvider();
        provider.reply("{\"score\":0.8,\"feedback\":\"PRIVATE_FEEDBACK\"}");
        var grader = new AssignmentAiGradingService(new ObjectMapper(), mock(FileHandler.class), provider.router, "https://api.github.com", "", "");
        var submission = submission(152L, assignment(1L, "test")); submission.setSubmitter(student(1L, "alice"));
        submission.setContent(Map.of("type", "text", "text", "PRIVATE_SUBMISSION"));
        MDC.put("aiSubmissionId", "previous-context");
        try (var logs = new Capture(AssignmentAiGradingService.class)) {
            assertEquals("failed", grader.grade(submission).status());
            assertTrue(logs.output().contains("submission=152 reason=invalid_six_band_assessment"));
            assertTrue(logs.output().contains("status=failed"));
            assertFalse(logs.output().contains("PRIVATE_"));
            assertEquals("previous-context", MDC.get("aiSubmissionId"));
        } finally { MDC.remove("aiSubmissionId"); }
    }
    @Test void unexpectedExceptionLogsOnlyTypeAndRestoresThreadContext() {
        var provider = new AiTestProvider();
        provider.fail(new IllegalStateException("PRIVATE_ERROR_MESSAGE"));
        var grader = new AssignmentAiGradingService(new ObjectMapper(), mock(FileHandler.class), provider.router, "https://api.github.com", "", "");
        var submission = submission(152L, assignment(1L, "test")); submission.setSubmitter(student(1L, "alice"));
        submission.setContent(Map.of("type", "text", "text", "PRIVATE_SUBMISSION"));
        try (var logs = new Capture(AssignmentAiGradingService.class)) {
            assertThrows(IllegalStateException.class, () -> grader.grade(submission));
            assertTrue(logs.output().contains("failureType=IllegalStateException"));
            assertFalse(logs.output().contains("PRIVATE_")); assertNull(MDC.get("aiSubmissionId"));
        }
    }
    private static class Capture implements AutoCloseable {
        private final Logger logger;
        private final Level previous;
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        Capture(Class<?> type) {
            logger = (Logger) LoggerFactory.getLogger(type); previous = logger.getLevel();
            appender.start(); logger.addAppender(appender); logger.setLevel(Level.INFO);
        }
        String output() { return appender.list.stream().map(ILoggingEvent::getFormattedMessage).collect(java.util.stream.Collectors.joining("\n")); }
        @Override public void close() { logger.detachAppender(appender); logger.setLevel(previous); appender.stop(); }
    }
}

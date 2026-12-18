package com.open.spring.mvc.aiconnections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.assignments.AssignmentSubmission;
import com.open.spring.mvc.assignments.AssignmentSubmissionJPA;
import com.open.spring.mvc.assignments.GradingOutcome;
import com.open.spring.mvc.assignments.GradingResult;
import com.open.spring.mvc.assignments.SubmissionGradingService;
import com.open.spring.mvc.automaticFRQFeedback.FeedbackRepository;
import com.open.spring.mvc.automaticFRQFeedback.GeminiFeedbackService;
import com.open.spring.mvc.geminiFRQgrading.Gemini;
import com.open.spring.mvc.geminiFRQgrading.GeminiController;
import com.open.spring.mvc.geminiFRQgrading.GeminiRepository;
import com.open.spring.mvc.stats.StatsController;
import com.open.spring.mvc.stats.StatsRepository;
import com.open.spring.mvc.synergy.SynergyGradeJpaRepository;

class AiLegacyGradingTest {
    private final AiConnectionService keys = AiTestProvider.signedIn(7);
    private final AiProviderClient client = mock(AiProviderClient.class);
    private final AiGradingRouter router = new AiGradingRouter(keys, client, "", "system-groq");

    @BeforeEach void configure() {
        when(keys.credential(7, AiProvider.gemini)).thenReturn(Optional.of("personal-gemini"));
        when(client.isConfigured(any())).thenReturn(true);
    }

    @Test void groqFeedbackKeepsTheLegacyGeminiResponseAndSavesOnlyOnce() throws Exception {
        var grades = mock(GeminiRepository.class);
        when(grades.save(any(Gemini.class))).thenAnswer(call -> {
            Gemini grade = call.getArgument(0);
            grade.setId(5L);
            return grade;
        });
        String feedback = "Grade: 0.85/1.0\nFeedback: Explain the loop condition.";
        when(client.generate(eq(AiProvider.gemini), eq("personal-gemini"), any())).thenReturn("missing grade");
        when(client.generate(eq(AiProvider.groq), eq("system-groq"), any())).thenReturn(feedback);

        MockMvcBuilders.standaloneSetup(new GeminiController(grades, router)).build()
                .perform(post("/api/gemini-frq/grade").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"Explain the loop.\",\"answer\":\"It counts down.\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(5))
                .andExpect(jsonPath("$.gradingResult").value(feedback))
                .andExpect(jsonPath("$.feedback").value(feedback))
                .andExpect(jsonPath("$.candidates[0].content.parts[0].text").value(feedback));
        verify(grades).save(any(Gemini.class));
    }

    @Test void structuredFeedbackFallsBackOnMalformedOutputAndPreservesLegacyScaleHandling() {
        var submissions = mock(AssignmentSubmissionJPA.class);
        var grading = mock(SubmissionGradingService.class);
        var feedback = mock(FeedbackRepository.class);
        var synergy = mock(SynergyGradeJpaRepository.class);
        var work = mock(AssignmentSubmission.class);
        when(submissions.findById(42L)).thenReturn(Optional.of(work));
        when(work.currentRevision()).thenReturn(3);
        when(work.getContent()).thenReturn(Map.of("notes", "Student answer"));
        when(feedback.save(any())).then(returnsFirstArg());
        when(grading.recordAiGrade(eq(42L), eq(3), any())).thenReturn(GradingResult.of(GradingOutcome.MANUAL_OVERRIDE_KEPT, null));
        String valid = """
                {"totalScore":0.8,"maxScore":1,"overallFeedback":["Good."],
                 "breakdown":[{"criterion":"Code","pointsEarned":0.8,"pointsPossible":1,"feedback":"Good."}]}
                """;
        when(client.generate(any(), any(), any())).thenReturn(
                valid.replace("\"breakdown\":", "\"ignored\":true,\"breakdown\":").replace("\"overallFeedback\":[\"Good.\"]", "\"overallFeedback\":null"),
                valid.replace("\"maxScore\":1", "\"maxScore\":9"));
        var service = new GeminiFeedbackService(router, new ObjectMapper(), feedback, submissions, grading, synergy);

        var saved = service.evaluateAndPersistForSubmission(42L);

        assertEquals(valid.replace("\"maxScore\":1", "\"maxScore\":9"), saved.getRawGeminiResponse());
        verify(feedback).save(any());
        verify(grading).recordAiGrade(eq(42L), eq(3), argThat(result -> Math.abs(result.grade() - 0.8 / 9.0) < 0.000001));
        verifyNoInteractions(synergy);
    }

    @Test void invalidStatsAnswerFallsBackAndLegacyClampingRemains() throws Exception {
        var stats = mock(StatsRepository.class);
        when(stats.save(any())).thenAnswer(call -> call.getArgument(0));
        when(client.generate(any(), any(), any())).thenReturn("No numeric score.", "0.91");

        MockMvcBuilders.standaloneSetup(new StatsController(stats, router))
                .setControllerAdvice(new AiConnectionExceptionHandler()).build()
                .perform(post("/api/stats/grade").contentType(MediaType.APPLICATION_JSON).content("""
                        {"username":"other","module":"ai","submodule":2,"question":"What?","response":"Answer"}
                        """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.grades").value(0.9));
        verify(client).generate(eq(AiProvider.groq), eq("system-groq"), any());
        verify(stats).save(argThat(saved -> saved.getGrades() == 0.9));
    }
}

package com.open.spring.mvc.assignments;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.open.spring.mvc.assignments.SixBandGradingFixtures.*;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.S3uploads.FileHandler;
import com.open.spring.mvc.aiconnections.AiGradingRouter;

class AssignmentAiGradingPolicyTest {
    private final AiGradingRouter router = mock(AiGradingRouter.class);
    private final AssignmentAiGradingService grader = new AssignmentAiGradingService(
        new ObjectMapper(), mock(FileHandler.class), router, "https://example.test", "", "");

    @ParameterizedTest @ValueSource(doubles={1,10,100})
    void everyBandScalesAndAllRequiredAssessmentsSurvivePersistenceOutput(double points) throws Exception {
        for (boolean fallback : List.of(false,true)) {
            for (double band : AiRubricAssessment.BANDS) {
                var work = work(points,fallback,false);
                when(router.generate(anyString(),isNull(),eq(0))).thenReturn(response(band,
                    List.of(component("Assignment",1,.8))));
                var result = grader.grade(work);
                assertEquals("graded",result.status());
                assertEquals(Math.round(points*band*100)/100.0,result.grade());
                assertEquals(fallback,result.usedDefaultRubric());
                for (String label : List.of("Weighted Work Attempted:","Weighted Score:","Understanding:",
                        "Execution:","Engagement:","Grade Rationale:","Next Learning Step:"))
                    assertTrue(result.feedback().contains(label));
            }
        }
    }
    @Test void serverWeightsAssessmentsWithoutRoundingCorrectnessIntoFinalBand() throws Exception {
        var work=work(1,true,true);
        when(router.generate(anyString(),isNull(),eq(2))).thenReturn(twoHacks());
        var result=grader.grade(work);
        assertEquals(.85,result.grade());
        assertTrue(result.feedback().contains("Weighted Score: 81.0%"));
        assertTrue(result.feedback().contains("Weighted Work Attempted: 100.0%"));
    }
    @Test void rejectsLegacyAndMalformedResultsInsteadOfInventingGrades() throws Exception {
        var work=work(1,true,false);
        for (String output:List.of("{\"score\":0.9,\"quality\":4,\"feedback\":\"fine\"}",
                response(.75,List.of(component("Assignment",1,.9))), "not JSON")) {
            when(router.generate(anyString(),isNull(),eq(0))).thenReturn(output);
            assertEquals("failed",grader.grade(work).status());
        }
    }
    @Test void lowersAnIneligibleBandInsteadOfFailing() throws Exception {
        var work=work(1,true,false);
        when(router.generate(anyString(),isNull(),eq(0))).thenReturn(response(.9,List.of(component("Assignment",.99,.9))));
        var result=grader.grade(work);
        assertEquals("graded",result.status());
        assertEquals(.88,result.grade());
        assertTrue(result.feedback().contains("Grade lowered from the AI's proposed 0.9"));
    }
    @Test void policyDistinguishesExemplarFromCompleteAndEncouragesRetries() throws Exception {
        when(router.generate(anyString(),isNull(),eq(0))).thenReturn(completeAssignment());
        assertEquals(.88,grader.grade(work(1,true,false)).grade());
        verify(router).generate(argThat(prompt -> prompt.contains("Optional extensions")
            && prompt.contains("must not be penalized") && prompt.contains("minimum eligibility")
            && prompt.contains("not verified MCQ answers")),isNull(),eq(0));
    }
    @Test void oldRubricUsesCurrentDefaultAndUnknownContentStaysUngraded() throws Exception {
        var work=work(1,false,false);
        work.getAssignment().setAiRubric("Score 0.9 — Old\nScore 0.55 — Missing");
        when(router.generate(anyString(),isNull(),eq(0))).thenReturn(completeAssignment());
        assertTrue(grader.grade(work).usedDefaultRubric());
        work.setContent(Map.of("type","file","filename","unsupported.pdf"));
        assertEquals("not_gradeable",grader.grade(work).status());
    }
    @Test void whitespaceOnlyEmptyWeightListStillMeansUnweightedAssignment() throws Exception {
        var work = work(1, true, false);
        work.getAssignment().setHackWeights("[ \n ]");
        when(router.generate(anyString(),isNull(),eq(0))).thenReturn(completeAssignment());
        assertEquals("graded",grader.grade(work).status());
    }
    private AssignmentSubmission work(double points,boolean fallback,boolean weighted) {
        var assignment=new Assignment(); assignment.setPoints(points);
        if(!fallback) {
            StringBuilder rubric=new StringBuilder(AssignmentRubricService.SCORING_POLICY_VERSION);
            for(double band:AiRubricAssessment.BANDS) rubric.append("\nScore ")
                .append(Math.round(points*band*100)/100.0).append(" — Criteria");
            assignment.setAiRubric(rubric.toString());
        }
        if(weighted) assignment.setHackWeights("[{\"hack\":\"Hack #1\",\"weight\":60},{\"hack\":\"Hack #2\",\"weight\":40}]");
        var work=new AssignmentSubmission(); work.setAssignment(assignment);
        work.setContent(Map.of("type","text","text","Current student work"));return work;
    }
}

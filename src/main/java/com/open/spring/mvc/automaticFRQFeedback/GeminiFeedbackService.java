package com.open.spring.mvc.automaticFRQFeedback;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.aiconnections.AiAnswer;
import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiPrompt;
import com.open.spring.mvc.aiconnections.AiProviderFailure;
import com.open.spring.mvc.assignments.AssignmentSubmissionJPA;
import com.open.spring.mvc.assignments.SubmissionGradingService;
import com.open.spring.mvc.synergy.SynergyGradeJpaRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
@RequiredArgsConstructor
public class GeminiFeedbackService {

    private final AiGradingRouter router;
    private final ObjectMapper objectMapper;
    private final FeedbackRepository feedbackRepository;
    private final AssignmentSubmissionJPA submissionRepo;
    private final SubmissionGradingService gradingService;
    private final SynergyGradeJpaRepository gradesRepo;

    private record Assessment(String raw, FeedbackResponse feedback) {}

    /**
     * Evaluate a submission, persist structured feedback, and update the submission grade.
     * Returns the saved Feedback entity.
     */
    @Transactional
    public Feedback evaluateAndPersistForSubmission(Long submissionId) {
        var submissionOpt = submissionRepo.findById(submissionId);
        if (submissionOpt.isEmpty()) {
            throw new IllegalArgumentException("Submission not found: " + submissionId);
        }

        var submission = submissionOpt.get();
        var assignment = submission.getAssignment();

        String year = String.valueOf(java.time.Year.now().getValue());
        Integer questionNumber = 1;
        String topic = assignment != null ? assignment.getType() : "";
        Integer maxScore = assignment != null && assignment.getPoints() != null ? assignment.getPoints().intValue() : 1;
        String rubric = assignment != null ? (assignment.getDescription() == null ? assignment.getName() : assignment.getDescription()) : "";

        java.util.Map<String, Object> contentMap = submission.getContent();
        String submissionText = "";
        if (contentMap != null) {
            Object url = contentMap.get("url");
            Object notes = contentMap.get("notes");
            submissionText = (url != null ? String.valueOf(url) : "") + (notes != null && !String.valueOf(notes).isEmpty() ? "\n" + notes : "");
        }

        String prompt = buildPrompt(year, questionNumber, topic, submissionText, rubric, maxScore);
        Assessment assessment = router.generateForCurrentUser(AiPrompt.text(prompt), this::parseAndValidate);
        FeedbackResponse parsed = assessment.feedback();

        // Serialize structured parts to JSON for storage
        String breakdownJson = toJsonSafe(parsed.getBreakdown());
        String overallJson = toJsonSafe(parsed.getOverallFeedback());
        String strengthsJson = toJsonSafe(parsed.getStrengths());
        String areasJson = toJsonSafe(parsed.getAreasForImprovement());

        Double totalScore = parsed.getTotalScore();
        Integer parsedMax = parsed.getMaxScore() != null ? parsed.getMaxScore() : maxScore;
        double normalized = 0.0;
        if (totalScore != null && parsedMax != null && parsedMax > 0) {
            normalized = totalScore / parsedMax;
        }

        // Save Feedback entity
        Feedback fb = new Feedback(submissionId,
                                   submission.getSubmitter() != null ? submission.getSubmitter().getId() : null,
                                   Integer.valueOf(year),
                                   questionNumber,
                                   1,
                                   totalScore,
                                   parsedMax,
                                   breakdownJson,
                                   overallJson,
                                   strengthsJson,
                                   areasJson,
                                   assessment.raw());

        Feedback saved = feedbackRepository.save(fb);

        String shortFeedback = parsed.getOverallFeedback() != null && !parsed.getOverallFeedback().isEmpty()
                ? String.join("; ", parsed.getOverallFeedback().subList(0, Math.min(3, parsed.getOverallFeedback().size())))
                : null;

        var outcome = gradingService.recordAiGrade(submissionId, submission.currentRevision(),
                com.open.spring.mvc.assignments.AssignmentAiGradingService.GradeResult.graded(normalized, null, shortFeedback, false))
                .outcome();
        if (outcome != com.open.spring.mvc.assignments.GradingOutcome.AI_GRADE_APPLIED) {
            log.info("AI grade for submission {} not made effective: {}", submissionId, outcome);
            return saved;
        }

        // Update SynergyGrade records for students
        try {
            for (com.open.spring.mvc.person.Person student : submission.getSubmitter().getMembers()) {
                com.open.spring.mvc.synergy.SynergyGrade assignedGrade = gradesRepo.findByAssignmentAndStudent(submission.getAssignment(), student);
                if (assignedGrade != null) {
                    assignedGrade.setGrade(normalized);
                    gradesRepo.save(assignedGrade);
                } else {
                    com.open.spring.mvc.synergy.SynergyGrade newGrade = new com.open.spring.mvc.synergy.SynergyGrade(normalized, submission.getAssignment(), student);
                    gradesRepo.save(newGrade);
                }
            }
        } catch (Exception ex) {
            // non-fatal: log and continue
            log.warn("Failed to update per-student SynergyGrade records", ex);
        }

        return saved;
    }

    private String toJsonSafe(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize JSON for storage", e);
            return "";
        }
    }

    private String buildPrompt(String year, Integer questionNumber, String topic,
                               String studentResponse, String rubric, Integer maxScore) {
        return String.format("""
            You are an AP exam grader. Evaluate the following student response and provide structured feedback.

            **FRQ Metadata:**
            - Year: %s
            - Question Number: %d
            - Topic: %s
            - Maximum Score: %d points

            **Student Response:**
            %s

            **Scoring Rubric:**
            %s

            **Instructions:**
            Provide your evaluation in the following JSON format (respond with ONLY valid JSON, no markdown or extra text):
            {
              "totalScore": <number between 0 and %d>,
              "maxScore": %d,
              "breakdown": [
                {
                  "criterion": "<rubric point name>",
                  "pointsEarned": <number>,
                  "pointsPossible": <number>,
                  "feedback": "<specific, actionable feedback>"
                }
              ],
              "overallFeedback": [
                "<key insight 1>",
                "<key insight 2>",
                "<key insight 3>"
              ],
              "strengths": [
                "<strength 1>",
                "<strength 2>"
              ],
              "areasForImprovement": [
                "<specific improvement area 1>",
                "<specific improvement area 2>"
              ]
            }

            Be specific, constructive, and educational in your feedback.
            """,
            year, questionNumber, topic, maxScore, studentResponse, rubric, maxScore, maxScore
        );
    }

    private Assessment parseAndValidate(String text) {
        FeedbackResponse feedback;
        try {
            feedback = objectMapper.treeToValue(AiAnswer.jsonObject(objectMapper, text), FeedbackResponse.class);
        } catch (JsonProcessingException e) {
            throw new AiProviderFailure.InvalidAnswer("The AI returned invalid feedback.");
        }
        if (feedback.getTotalScore() == null || feedback.getMaxScore() == null
                || feedback.getBreakdown() == null || feedback.getOverallFeedback() == null
                || feedback.getBreakdown().isEmpty()) {
            throw new AiProviderFailure.InvalidAnswer("The AI returned incomplete feedback.");
        }
        return new Assessment(text, feedback);
    }
}
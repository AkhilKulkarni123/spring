package com.open.spring.mvc.assignments;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.open.spring.mvc.aiconnections.AiGradingRouter;
import com.open.spring.mvc.aiconnections.AiPrompt;
import com.open.spring.mvc.aiconnections.AiProviderFailure;
import com.open.spring.mvc.person.Person;

/**
 * Generates a thorough, assignment-specific AI grading rubric from the assignment's
 * own page content, instead of every assignment relying on the generic
 * {@link Assignment#DEFAULT_AI_RUBRIC}. Failures always fall back to the caller using
 * that default — rubric generation is a best-effort enhancement, never a hard
 * dependency of assignment creation.
 */
@Service
public class AssignmentRubricService {

    static final String SCORING_POLICY_VERSION = "AI scoring policy: six-bands-v2";

    private static final Logger logger = LoggerFactory.getLogger(AssignmentRubricService.class);
    private static final int MAX_PAGE_CONTENT_CHARS = 24000;
    private static final Pattern TIER_SCORE = Pattern.compile("(?im)^[\\s#*_]*Score\\s+([0-9]+(?:\\.[0-9]+)?)\\b");
    // "Hack #1 (Weight: 60%)" as it appears in the page text (markdown heading, HTML stripped).
    private static final Pattern WEIGHTED_HACK = Pattern.compile(
            "(?i)\\bHack\\s*#?\\s*(\\d+)\\s*[(\\[]?\\s*(?:weight|worth)\\s*[:=-]?\\s*(\\d+(?:\\.\\d+)?)\\s*%?\\s*[)\\]]?");
    private static final int MAX_HACK_INSTRUCTION_CHARS = 600;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final AiGradingRouter aiRouter;

    public AssignmentRubricService(AiGradingRouter aiRouter) {
        this.aiRouter = aiRouter;
    }

    /**
     * @param assignmentName the assignment's name/title
     * @param description    the assignment's short description, if any
     * @param pageContent    the full text of the assignment/lesson page this assignment
     *                       was created from — the primary grounding for the rubric
     * @param maxScore       the assignment's configured maximum score
     * @return a tiered grading rubric, or {@code null} if generation isn't possible
     *         (no usable provider, empty page content, or an invalid response)
     */
    public String generateRubric(
            String assignmentName,
            String description,
            String pageContent,
            Double maxScore) {
        return generateRubric(assignmentName, description, pageContent, maxScore, null);
    }

    /** Only explicit user actions may supply personal API credentials. */
    public String generateRubric(
            String assignmentName,
            String description,
            String pageContent,
            Double maxScore,
            Person requester) {
        if (maxScore == null || !Double.isFinite(maxScore) || maxScore <= 0) {
            logger.warn("Skipping assignment rubric generation for '{}': invalid maximum score {}",
                    assignmentName, maxScore);
            return null;
        }

        String sourceContent = pageContent == null || pageContent.isBlank()
                ? (description == null || description.isBlank() ? assignmentName : description)
                : pageContent;
        if (sourceContent == null || sourceContent.isBlank()) {
            logger.warn("Skipping assignment rubric generation: assignment has no name, description, or page content");
            return null;
        }

        String prompt = buildPrompt(assignmentName, description, sourceContent, maxScore);

        try {
            return aiRouter.generate(AiPrompt.rubric(prompt), requester, text -> {
                String rubric = SCORING_POLICY_VERSION + "\n\n" + text.trim();
                if (!isAiRubricReady(rubric, maxScore)) {
                    throw new AiProviderFailure.InvalidAnswer("The rubric is missing required tiers or uses the wrong scale.");
                }
                return rubric;
            });
        } catch (AiProviderFailure e) {
            logger.warn("Assignment rubric generation failed interactive={} httpStatus={} operational={}",
                    requester != null, e.getHttpStatus(), e.isOperational());
            return null;
        }
    }

    /** The scale grades are stored on: the assignment's points, or 1 when points aren't set. */
    public static double maxScore(Double points) {
        return points == null || !Double.isFinite(points) || points <= 0 ? 1.0 : points;
    }

    /**
     * The highest score the AI may give: 90% of the points, for completed work.
     * Full marks remain available to the teacher.
     */
    public static double aiTopScore(double maxScore) {
        return scaledScore(maxScore, 0.9);
    }

    private static double scaledScore(double maxScore, double fraction) {
        return Math.round(maxScore * fraction * 100.0) / 100.0;
    }

    /** Shared scoring instructions for rubric generation and submission grading. */
    static String gradingPolicy(double maxScore) {
        return """
                OCS INTELLIGENCE GRADING POLICY
                Grade the current supplied submission as evidence of understanding, execution, and meaningful engagement.
                Final AI grade must be exactly 0.90, 0.88, 0.85, 0.77, 0.66, or 0.55 of assignment points.
                0.90 High Quality / Exemplar: 100% meaningfully attempted; exceptional understanding and substantially correct execution without meaningful mistakes. Optional extensions, extra polish, or verbosity are not required.
                0.88 Complete / Strong Understanding: at least 95% attempted; required understanding is demonstrated and small imperfections are acceptable.
                0.85 Mostly Complete / Developing Understanding: at least 90% attempted; meaningful errors, omissions, or misunderstandings remain.
                0.77 Limited / Partial Understanding: at least 70% attempted; substantial requirements are missing, incomplete, or incorrect.
                0.66 Insufficient / Minimal Understanding: at least 50% attempted; significant gaps remain in understanding or execution.
                0.55 No Meaningful Attempt: less than 50% meaningfully attempted, unchanged starter code, irrelevant work, or entirely incorrect work.
                Attempt thresholds are minimum eligibility, not guaranteed grades. Correctness and understanding may justify a lower band even when all work was attempted. Do not mechanically average qualitative dimensions.
                Measure meaningful work attempted separately from correctness. Copying starter code, irrelevant content, or merely entering an answer is not meaningful engagement. Do not infer motivation or persistence from answer length, style, or unavailable history.
                Retries, feedback requests, and incremental completion are encouraged and must not be penalized. Do not assume previous or later work belongs to the current submission.
                Use assignment-defined weights unchanged. Do not let strong work in one component hide missing work elsewhere. Recognize equivalent correct solutions and distinguish small errors from fundamental misunderstanding.
                Grade only stated requirements; do not invent implied requirements or deduct repeatedly for the same underlying error. Engagement is an assessment of supplied evidence, not a claim about personal character or motivation.
                """;
    }

    /**
     * Whether {@code rubric} is an assignment-specific AI rubric that grading can trust: not the
     * built-in default, marked with the current policy version and all six scaled tiers.
     * Older policies and rubrics on the wrong points scale are regenerated.
     */
    public static boolean isAiRubricReady(String rubric, Double points) {
        if (rubric == null || rubric.isBlank() || !rubric.contains(SCORING_POLICY_VERSION)
                || rubric.strip().equals(Assignment.DEFAULT_AI_RUBRIC.strip())) {
            return false;
        }
        double scale = maxScore(points);
        var expected = new java.util.ArrayList<>(AiRubricAssessment.BANDS.stream()
                .map(band -> scaledScore(scale, band)).toList());
        Matcher matcher = TIER_SCORE.matcher(rubric);
        while (matcher.find()) {
            double tier = Double.parseDouble(matcher.group(1));
            if (!expected.remove(Double.valueOf(tier))) {
                return false;
            }
        }
        return expected.isEmpty();
    }

    /** Submission types the submit endpoints understand (Assignment#assignmentType). */
    public static final List<String> SUBMISSION_TYPES = List.of("text", "link", "github_issue", "code", "file");

    private static final Pattern DUE_DATE = Pattern.compile("^(0?[1-9]|1[0-2])/(0?[1-9]|[12][0-9]|3[01])/\\d{4}$");

    /**
     * One result of {@link #runChecks}: {@code ok} false means the assignment has that problem, and
     * {@code fix} says how the tracker's Fix button repairs it (see {@link Fix}).
     */
    public record Check(String check, boolean ok, String message, Fix fix) {
    }

    /**
     * How a failed check is fixed from the tracker. EDIT_* open the edit form on that field,
     * REGENERATE_RUBRIC asks the AI for a new rubric, REGRADE_OUT_OF_RANGE re-grades submissions
     * above the points, and NONE means there is nothing to do but wait (the AI queue).
     */
    public enum Fix {
        EDIT_NAME, EDIT_POINTS, EDIT_DUE_DATE, EDIT_SUBMISSION_TYPE, EDIT_CONTENT_URL, REGENERATE_RUBRIC,
        REGRADE_OUT_OF_RANGE, NONE
    }

    /**
     * Health checks for the tracker's "Run checks" tool: flags missing or invalid values that make
     * an assignment fail to accept submissions or grade correctly.
     */
    public static List<Check> runChecks(Assignment assignment, List<AssignmentSubmission> submissions) {
        List<Check> checks = new java.util.ArrayList<>();
        String name = assignment.getName();
        checks.add(new Check("Name", name != null && !name.isBlank(), "Assignment name is blank", Fix.EDIT_NAME));
        Double points = assignment.getPoints();
        checks.add(new Check("Points", points != null && points > 0, "Points must be greater than 0 (got " + points + ")",
                Fix.EDIT_POINTS));
        String due = assignment.getDueDate();
        checks.add(new Check("Due date", due != null && DUE_DATE.matcher(due.trim()).matches(),
                "Due date must be MM/DD/YYYY (got " + due + ")", Fix.EDIT_DUE_DATE));
        String type = assignment.getAssignmentType();
        checks.add(new Check("Submission type",
                type != null && SUBMISSION_TYPES.contains(type.trim().toLowerCase(java.util.Locale.ROOT)),
                "Submission type must be one of " + SUBMISSION_TYPES + " (got " + type + ")", Fix.EDIT_SUBMISSION_TYPE));
        String contentUrl = assignment.getContentUrl();
        checks.add(new Check("Content URL", contentUrl != null && !contentUrl.isBlank(),
                "No content URL, so the frontend page can't find this assignment", Fix.EDIT_CONTENT_URL));
        checks.add(new Check("AI rubric", isAiRubricReady(assignment.getAiRubric(), points),
                "AI rubric is missing or not on this assignment's points scale; grading falls back to the default rubric",
                Fix.REGENERATE_RUBRIC));
        double max = maxScore(points);
        long overPoints = submissions.stream()
                .filter(s -> s.getGrade() != null && s.getGrade() > max + 0.000001).count();
        checks.add(new Check("Grades in range", overPoints == 0, overPoints + " submission(s) graded above the points",
                Fix.REGRADE_OUT_OF_RANGE));
        long queued = submissions.stream().filter(s -> Boolean.TRUE.equals(s.getNeedsAiRegrade())).count();
        checks.add(new Check("AI queue", queued == 0, queued + " submission(s) still waiting for an AI grade", Fix.NONE));
        return checks;
    }

    /**
     * One weighted hack from the assignment page. {@code weight} is as written on the page
     * (60 for "60%"); grading normalizes by the total so weights needn't add up to 100.
     */
    public record HackWeight(String hack, double weight, String instructions) {
    }

    /**
     * Finds the page's weighted hacks, each with the instructions that follow its heading.
     * Fewer than two weighted hacks means there is nothing to weight, so the list is empty.
     */
    public static List<HackWeight> parseHackWeights(String pageContent) {
        if (pageContent == null || pageContent.isBlank()) {
            return List.of();
        }
        List<java.util.regex.MatchResult> headings = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        Matcher matcher = WEIGHTED_HACK.matcher(pageContent);
        while (matcher.find()) {
            // The first heading for each hack number wins; later mentions are just text.
            if (Double.parseDouble(matcher.group(2)) > 0 && seen.add(matcher.group(1))) {
                headings.add(matcher.toMatchResult());
            }
        }
        if (headings.size() < 2) {
            return List.of();
        }
        List<HackWeight> hacks = new java.util.ArrayList<>();
        for (int i = 0; i < headings.size(); i++) {
            java.util.regex.MatchResult heading = headings.get(i);
            int end = i + 1 < headings.size() ? headings.get(i + 1).start() : pageContent.length();
            String instructions = pageContent.substring(heading.end(), end).replaceAll("\\s+", " ").strip();
            if (instructions.length() > MAX_HACK_INSTRUCTION_CHARS) {
                instructions = instructions.substring(0, MAX_HACK_INSTRUCTION_CHARS) + "…";
            }
            hacks.add(new HackWeight("Hack #" + heading.group(1), Double.parseDouble(heading.group(2)), instructions));
        }
        return hacks;
    }

    /** {@link #parseHackWeights} as the JSON stored in {@link Assignment#getHackWeights}, or null when there are none. */
    public static String hackWeightsJson(String pageContent) {
        List<HackWeight> hacks = parseHackWeights(pageContent);
        if (hacks.isEmpty()) {
            return null;
        }
        try {
            return JSON.writeValueAsString(hacks);
        } catch (Exception e) {
            return null;
        }
    }

    /** Reads {@link Assignment#getHackWeights}; empty when unset or unreadable. */
    public static List<HackWeight> readHackWeights(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return List.of(JSON.readValue(json, HackWeight[].class));
        } catch (Exception e) {
            logger.warn("Ignoring unreadable hack weights: {}", e.getMessage());
            return List.of();
        }
    }

    private String buildPrompt(String assignmentName, String description, String pageContent, double maxScore) {
        List<HackWeight> hacks = parseHackWeights(pageContent);
        String hackWeighting = "";
        if (!hacks.isEmpty()) {
            StringBuilder weights = new StringBuilder(
                    "\nThis assignment's hacks are weighted; Spring calculates attempted and earned totals, while the model proposes one of the six eligible bands:\n");
            double total = hacks.stream().mapToDouble(HackWeight::weight).sum();
            for (HackWeight hack : hacks) {
                weights.append(" ").append(hack.hack()).append(": ")
                        .append(formatScore(Math.round(hack.weight() / total * 1000.0) / 10.0)).append("%\n");
            }
            weights.append("Each tier's indicators must cover every hack, with emphasis in proportion to its weight.\n");
            hackWeighting = weights.toString();
        }
        String[] labels = {"High Quality / Exemplar", "Complete / Strong Understanding",
                "Mostly Complete / Developing Understanding", "Limited / Partial Understanding",
                "Insufficient / Minimal Understanding", "No Meaningful Attempt"};
        StringBuilder tiers = new StringBuilder();
        for (int i = 0; i < labels.length; i++) {
            tiers.append("Score ").append(formatScore(scaledScore(maxScore, AiRubricAssessment.BANDS.get(i))))
                    .append(" — ").append(labels[i]).append("\n<Assignment-specific criteria for this band>\n\n");
        }
        return """
                Write an assignment-specific rubric with exactly six tiers. Ground each tier in stated requirements.
                Assignment: %s
                Description: %s
                Maximum points: %s
                %s
                ASSIGNMENT PAGE CONTENT:
                %s
                %s
                Use these exact scaled headings, filling in criteria for each band. No new criteria or extra tiers.
                %s
                Return only rubric text; no JSON, preamble, or code fences.
                """.formatted(assignmentName == null ? "" : assignmentName, description == null ? "" : description,
                        formatScore(maxScore), hackWeighting, limitPageContent(pageContent), gradingPolicy(maxScore), tiers);
    }

    private String limitPageContent(String pageContent) {
        if (pageContent.length() <= MAX_PAGE_CONTENT_CHARS) {
            return pageContent;
        }
        return pageContent.substring(0, MAX_PAGE_CONTENT_CHARS)
                + "\n\n[Remaining page content omitted for rubric generation.]";
    }

    private static String formatScore(double score) {
        return java.math.BigDecimal.valueOf(score).stripTrailingZeros().toPlainString();
    }
}

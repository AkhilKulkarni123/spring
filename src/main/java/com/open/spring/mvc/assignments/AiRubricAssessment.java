package com.open.spring.mvc.assignments;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Validates AI component judgments and calculates totals using assignment-owned weights. A proposed
 * band above what the weighted attempted work allows is lowered to the highest eligible band rather
 * than rejected; a malformed reply (missing or unknown components, bad fractions, an unsupported
 * band, missing explanations) is still rejected.
 */
record AiRubricAssessment(double band, double attemptedPercent, double earnedPercent, String summary) {
    static final List<Double> BANDS = List.of(0.9, 0.88, 0.85, 0.77, 0.66, 0.55);
    private static final List<Double> MINIMUM_ATTEMPT = List.of(1.0, 0.95, 0.9, 0.7, 0.5, 0.0);

    static AiRubricAssessment parse(JsonNode result, List<AssignmentRubricService.HackWeight> hacks) {
        JsonNode grade = result.path("grade");
        if (!grade.isNumber() || !BANDS.contains(grade.asDouble())) throw invalid();
        List<AssignmentRubricService.HackWeight> components = components(hacks);
        JsonNode assessments = result.path("components");
        if (!assessments.isArray() || assessments.size() != components.size()) throw invalid();
        Set<String> seen = new HashSet<>();
        BigDecimal attempted = BigDecimal.ZERO, earned = BigDecimal.ZERO, total = BigDecimal.ZERO;
        StringBuilder details = new StringBuilder();
        for (JsonNode assessment : assessments) {
            var definition = component(assessment.path("component").asText(""), components);
            String id = definition.hack();
            if (!seen.add(id)) throw invalid();
            double attempt = fraction(assessment.path("attempted"));
            double score = fraction(assessment.path("earned"));
            if (score > attempt) throw invalid();
            BigDecimal weight = BigDecimal.valueOf(definition.weight());
            details.append("\n").append(id).append(": attempted ").append(percent(BigDecimal.valueOf(attempt)))
                    .append("%, earned ").append(percent(BigDecimal.valueOf(score))).append("%");
            total = total.add(weight);
            attempted = attempted.add(weight.multiply(BigDecimal.valueOf(attempt)));
            earned = earned.add(weight.multiply(BigDecimal.valueOf(score)));
        }
        BigDecimal attemptFraction = attempted.divide(total, MathContext.DECIMAL128);
        double proposed = grade.asDouble();
        double band = eligibleBand(proposed, attemptFraction, earned.signum() == 0);
        double attemptPercent = percent(attemptFraction);
        double earnedPercent = percent(earned.divide(total, MathContext.DECIMAL128));
        String lowered = band == proposed ? "" : "\nGrade lowered from the AI's proposed " + proposed + " because "
                + (earned.signum() == 0 ? "no component earned credit."
                        : "the weighted work attempted does not meet that band's minimum.");
        String summary = "AI-assessed evidence (not verified test results)\nWeighted Work Attempted: " + attemptPercent
                + "%\nWeighted Score: " + earnedPercent + "%\nFinal AI Grade: " + band + lowered
                + "\nUnderstanding: " + explanation(result, "understanding")
                + "\nExecution: " + explanation(result, "execution")
                + "\nEngagement: " + explanation(result, "engagement")
                + "\nGrade Rationale: " + explanation(result, "rationale")
                + "\nNext Learning Step: " + explanation(result, "nextStep")
                + "\nComponent assessments (AI):" + details;
        return new AiRubricAssessment(band, attemptPercent, earnedPercent, summary);
    }

    /**
     * The proposed band, or the highest lower band the weighted attempted work qualifies for. A grade
     * is only ever lowered, never raised. No earned credit at all qualifies only for 0.55.
     */
    static double eligibleBand(double proposed, BigDecimal attemptFraction, boolean nothingEarned) {
        if (nothingEarned) return BANDS.get(BANDS.size() - 1);
        for (int i = BANDS.indexOf(proposed); i < BANDS.size(); i++) {
            if (attemptFraction.compareTo(BigDecimal.valueOf(MINIMUM_ATTEMPT.get(i))) >= 0) return BANDS.get(i);
        }
        return BANDS.get(BANDS.size() - 1);
    }

    /**
     * The component a reply names: its exact identifier, or else the one identifier the reply starts
     * with, followed by something other than a letter or digit (a model sometimes copies the whole
     * prompt line, "Hack #1 (weight 20.0): ..."). "Hack #10" never counts as "Hack #1".
     */
    static AssignmentRubricService.HackWeight component(String named, List<AssignmentRubricService.HackWeight> components) {
        String name = named.strip();
        for (var c : components) {
            if (c.hack().equals(name)) return c;
        }
        var prefixed = components.stream().filter(c -> name.startsWith(c.hack())
                && !Character.isLetterOrDigit(name.charAt(c.hack().length()))).toList();
        if (prefixed.size() != 1) throw invalid();
        return prefixed.get(0);
    }

    static List<AssignmentRubricService.HackWeight> components(List<AssignmentRubricService.HackWeight> hacks) {
        Set<String> ids = new HashSet<>();
        for (var hack : hacks) {
            if (hack.hack() == null || hack.hack().isBlank() || !ids.add(hack.hack())
                    || !Double.isFinite(hack.weight()) || hack.weight() <= 0) throw invalid();
        }
        return hacks.isEmpty() ? List.of(new AssignmentRubricService.HackWeight("Assignment", 1, "All stated assignment requirements")) : hacks;
    }

    int quality() { return band >= 0.88 ? 4 : band >= 0.77 ? 3 : 2; }

    private static double fraction(JsonNode node) {
        if (!node.isNumber() || !Double.isFinite(node.asDouble()) || node.asDouble() < 0 || node.asDouble() > 1) throw invalid();
        return node.asDouble();
    }
    private static String explanation(JsonNode result, String field) {
        JsonNode node = result.path(field);
        if (!node.isTextual() || node.asText().isBlank() || node.asText().strip().length() > 240) throw invalid();
        return node.asText().strip();
    }
    private static double percent(BigDecimal fraction) {
        return fraction.multiply(BigDecimal.valueOf(100)).setScale(2, java.math.RoundingMode.HALF_UP).doubleValue();
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Incomplete or inconsistent six-band assessment"); }
}

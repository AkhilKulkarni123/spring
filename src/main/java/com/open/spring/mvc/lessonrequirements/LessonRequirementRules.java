package com.open.spring.mvc.lessonrequirements;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Whether a student has met a lesson requirement: pure functions, no database.
 *
 * A requirement says "complete any N lessons from unit U", where U is a lesson unit key such as
 * "java:2" (the Pages sync derives it from the lesson's primary topic and title). A lesson counts once the
 * student, or a group the student belongs to, has at least one submission for it. Revisions and
 * duplicate rows of the same lesson count once. Work submitted after the requirement's due date
 * still counts, and is marked late.
 */
public final class LessonRequirementRules {

    private LessonRequirementRules() {
    }

    /** What the requirement asks for. A null dueDate means no due date. */
    public record Rule(String unit, int requiredCount, LocalDate dueDate) {
    }

    /** An assignment, with the unit the Pages sync gave it. */
    public record Lesson(Long assignmentId, String name, String contentUrl, String unit) {
    }

    /**
     * One submission row of a lesson. submitterPersonIds is the student for a solo submission, or
     * the group's members. submittedAt is when it was first submitted, or null when that isn't known.
     */
    public record LessonSubmission(Lesson lesson, Set<Long> submitterPersonIds, LocalDateTime submittedAt) {
    }

    /** A lesson that counted toward the requirement. */
    public record CountedLesson(Long assignmentId, String name, String contentUrl, LocalDateTime firstSubmittedAt,
            boolean late) {
    }

    /** The student's standing: met when completedCount reaches requiredCount. */
    public record Completion(int completedCount, int requiredCount, boolean met, List<CountedLesson> lessons) {
    }

    /** Counts the distinct lessons of the rule's unit that the student has submitted. */
    public static Completion completion(Rule rule, Long personId, Collection<LessonSubmission> submissions) {
        Map<Long, CountedLesson> counted = new LinkedHashMap<>();
        for (LessonSubmission submission : submissions) {
            Lesson lesson = submission.lesson();
            if (!belongsToRule(rule, lesson) || !submission.submitterPersonIds().contains(personId)) {
                continue;
            }
            LocalDateTime first = earlier(submission.submittedAt(),
                    counted.containsKey(lesson.assignmentId()) ? counted.get(lesson.assignmentId()).firstSubmittedAt() : null);
            counted.put(lesson.assignmentId(), new CountedLesson(lesson.assignmentId(), lesson.name(),
                    lesson.contentUrl(), first, isLate(first, rule.dueDate())));
        }
        List<CountedLesson> lessons = counted.values().stream()
                .sorted(Comparator.comparing(CountedLesson::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .toList();
        return new Completion(lessons.size(), rule.requiredCount(), lessons.size() >= rule.requiredCount(), lessons);
    }

    /**
     * Units in reading order: by topic (the part before the last ':', as in "java:2"), then
     * numbers by value ("java:2" before "java:10"), then other names alphabetically.
     */
    public static final Comparator<String> UNIT_ORDER = Comparator
            .comparing(LessonRequirementRules::topicOf, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(unit -> asNumber(numberOf(unit)) == null)
            .thenComparing(unit -> asNumber(numberOf(unit)), Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(String.CASE_INSENSITIVE_ORDER);

    private static boolean belongsToRule(Rule rule, Lesson lesson) {
        return Objects.equals(rule.unit(), lesson.unit());
    }

    private static String topicOf(String unit) {
        int colon = unit.lastIndexOf(':');
        return colon < 0 ? "" : unit.substring(0, colon);
    }

    private static String numberOf(String unit) {
        return unit.substring(unit.lastIndexOf(':') + 1);
    }

    // Unknown first-submission times (older rows) are never called late.
    private static boolean isLate(LocalDateTime firstSubmittedAt, LocalDate dueDate) {
        return firstSubmittedAt != null && dueDate != null && firstSubmittedAt.toLocalDate().isAfter(dueDate);
    }

    private static LocalDateTime earlier(LocalDateTime a, LocalDateTime b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isBefore(b) ? a : b;
    }

    private static Long asNumber(String unit) {
        try {
            return Long.parseLong(unit.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

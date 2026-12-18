package com.open.spring.mvc.lessonrequirements;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.open.spring.mvc.lessonrequirements.LessonRequirementRules.Completion;
import com.open.spring.mvc.lessonrequirements.LessonRequirementRules.Lesson;
import com.open.spring.mvc.lessonrequirements.LessonRequirementRules.LessonSubmission;
import com.open.spring.mvc.lessonrequirements.LessonRequirementRules.Rule;

class LessonRequirementRulesTest {

    private static final long ALEX = 1L;
    private static final long BLAKE = 2L;
    private static final LocalDate DUE = LocalDate.of(2027, 1, 15);
    private static final Rule TWO_FROM_UNIT_1 = new Rule("java:1", 2, DUE);

    private static Lesson lesson(long id, String unit) {
        return new Lesson(id, "Lesson " + id, "csa/lesson-" + id, unit);
    }

    private static final Lesson ONE = lesson(10, "java:1");
    private static final Lesson TWO = lesson(11, "java:1");
    private static final Lesson THREE = lesson(12, "java:1");

    private static LessonSubmission solo(Lesson lesson, long personId, LocalDateTime at) {
        return new LessonSubmission(lesson, Set.of(personId), at);
    }

    private static LocalDateTime on(int month, int day) {
        return LocalDateTime.of(month == 12 ? 2026 : 2027, month, day, 10, 0);
    }

    @Test
    void soloSubmissionsCountTowardTheStudent() {
        Completion completion = LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX,
                List.of(solo(ONE, ALEX, on(12, 1)), solo(TWO, ALEX, on(12, 2))));

        assertEquals(2, completion.completedCount());
        assertEquals(2, completion.requiredCount());
        assertTrue(completion.met());
        assertEquals(List.of(10L, 11L), completion.lessons().stream().map(l -> l.assignmentId()).toList());
    }

    @Test
    void oneLessonShortIsNotMet() {
        Completion completion = LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX,
                List.of(solo(ONE, ALEX, on(12, 1))));

        assertEquals(1, completion.completedCount());
        assertFalse(completion.met());
    }

    @Test
    void aGroupSubmissionCountsForEveryMember() {
        LessonSubmission team = new LessonSubmission(ONE, Set.of(ALEX, BLAKE), on(12, 1));

        assertEquals(1, LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX, List.of(team)).completedCount());
        assertEquals(1, LessonRequirementRules.completion(TWO_FROM_UNIT_1, BLAKE, List.of(team)).completedCount());
        assertEquals(0, LessonRequirementRules.completion(TWO_FROM_UNIT_1, 3L, List.of(team)).completedCount());
    }

    @Test
    void anotherStudentsSubmissionDoesNotCount() {
        Completion completion = LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX,
                List.of(solo(ONE, BLAKE, on(12, 1))));

        assertEquals(0, completion.completedCount());
    }

    @Test
    void severalSubmissionsOfOneLessonCountOnceWithTheEarliestTime() {
        // A solo row, an older duplicate row and a group row for the same lesson.
        Completion completion = LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX, List.of(
                solo(ONE, ALEX, on(12, 5)),
                solo(ONE, ALEX, on(12, 3)),
                new LessonSubmission(ONE, Set.of(ALEX, BLAKE), null)));

        assertEquals(1, completion.completedCount());
        assertEquals(on(12, 3), completion.lessons().get(0).firstSubmittedAt());
    }

    @Test
    void lessonsOfAnotherUnitOrTopicAreIgnored() {
        Lesson otherUnit = lesson(20, "java:2");
        Lesson otherTopic = lesson(21, "python:1");
        Lesson noUnit = lesson(22, null);

        Completion completion = LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX, List.of(
                solo(otherUnit, ALEX, on(12, 1)),
                solo(otherTopic, ALEX, on(12, 1)),
                solo(noUnit, ALEX, on(12, 1)),
                solo(TWO, ALEX, on(12, 1))));

        assertEquals(1, completion.completedCount());
        assertEquals(11L, completion.lessons().get(0).assignmentId());
    }

    @Test
    void workAfterTheDueDateStillCountsAndIsMarkedLate() {
        Completion completion = LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX, List.of(
                solo(ONE, ALEX, LocalDateTime.of(2027, 1, 15, 23, 59)),
                solo(TWO, ALEX, LocalDateTime.of(2027, 1, 16, 0, 1))));

        assertTrue(completion.met());
        assertFalse(completion.lessons().get(0).late(), "the due date itself is on time");
        assertTrue(completion.lessons().get(1).late());
    }

    @Test
    void anUnknownSubmissionTimeIsNeverLate() {
        Completion completion = LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX,
                List.of(solo(ONE, ALEX, null)));

        assertNull(completion.lessons().get(0).firstSubmittedAt());
        assertFalse(completion.lessons().get(0).late());
    }

    @Test
    void withoutADueDateNothingIsLate() {
        Rule noDueDate = new Rule("java:1", 1, null);

        Completion completion = LessonRequirementRules.completion(noDueDate, ALEX,
                List.of(solo(THREE, ALEX, on(6, 1))));

        assertFalse(completion.lessons().get(0).late());
    }

    @Test
    void moreLessonsThanRequiredAreAllListed() {
        Completion completion = LessonRequirementRules.completion(TWO_FROM_UNIT_1, ALEX, List.of(
                solo(ONE, ALEX, on(12, 1)), solo(TWO, ALEX, on(12, 1)), solo(THREE, ALEX, on(12, 1))));

        assertEquals(3, completion.completedCount());
        assertTrue(completion.met());
    }

    @Test
    void unitsSortByTopicThenNumbersByValueThenNames() {
        List<String> units = new java.util.ArrayList<>(
                List.of("python:3", "java:Review", "java:10", "java:2", "java:1", "javascript:3"));
        units.sort(LessonRequirementRules.UNIT_ORDER);

        assertEquals(List.of("java:1", "java:2", "java:10", "java:Review", "javascript:3", "python:3"), units);
    }
}

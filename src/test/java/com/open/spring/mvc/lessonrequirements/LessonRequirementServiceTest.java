package com.open.spring.mvc.lessonrequirements;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.assignments.Assignment;
import com.open.spring.mvc.assignments.AssignmentJpaRepository;
import com.open.spring.mvc.assignments.AssignmentSubmission;
import com.open.spring.mvc.assignments.AssignmentSubmissionJPA;
import com.open.spring.mvc.assignments.SubmissionGradeEventEntity;
import com.open.spring.mvc.assignments.SubmissionGradeEventJpaRepository;
import com.open.spring.mvc.groups.Groups;
import com.open.spring.mvc.lessonrequirements.LessonRequirementService.ProgressRow;
import com.open.spring.mvc.lessonrequirements.LessonRequirementService.RequirementInput;
import com.open.spring.mvc.lessonrequirements.LessonRequirementService.RequirementView;
import com.open.spring.mvc.lessonrequirements.LessonRequirementService.UnitView;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

class LessonRequirementServiceTest {

    private static final String UNIT = "java:1";

    private final LessonRequirementJpaRepository requirementRepo = mock(LessonRequirementJpaRepository.class);
    private final AssignmentJpaRepository assignmentRepo = mock(AssignmentJpaRepository.class);
    private final AssignmentSubmissionJPA submissionRepo = mock(AssignmentSubmissionJPA.class);
    private final SubmissionGradeEventJpaRepository eventRepo = mock(SubmissionGradeEventJpaRepository.class);
    private final PersonJpaRepository personRepo = mock(PersonJpaRepository.class);

    private LessonRequirementService service;
    private Person teacher;
    private Person alex;
    private Person blake;

    @BeforeEach
    void setUp() {
        service = new LessonRequirementService(requirementRepo, assignmentRepo, submissionRepo, eventRepo, personRepo);

        teacher = person(100L, "mort", "ROLE_TEACHER");
        alex = person(1L, "alex", "ROLE_STUDENT");
        blake = person(2L, "blake", "ROLE_STUDENT");
        when(personRepo.findAllById(any())).thenAnswer(invocation -> {
            List<Person> found = new ArrayList<>();
            for (Object id : (Iterable<?>) invocation.getArgument(0)) {
                Arrays.asList(alex, blake).stream().filter(p -> p.getId().equals(id)).forEach(found::add);
            }
            return found;
        });
        when(requirementRepo.save(any(LessonRequirement.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    private static Person person(Long id, String uid, String role) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setName(uid);
        person.setRoles(new ArrayList<>(List.of("ROLE_USER", role)));
        return person;
    }

    private static Assignment lesson(long id, String unit) {
        Assignment assignment = new Assignment("Lesson " + id, "auto-created", null, 1.0, "01/15/2027", "file");
        assignment.setId(id);
        assignment.setContentUrl("csa/lesson-" + id);
        assignment.setUnit(unit);
        return assignment;
    }

    private void unitOneHasLessons(Assignment... lessons) {
        when(assignmentRepo.findByUnit(UNIT)).thenReturn(List.of(lessons));
    }

    private static RequirementInput input(String unit, Integer count, String due, List<Long> students) {
        return new RequirementInput(unit, count, due, students);
    }

    private String refusal(RequirementInput input) {
        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.create(teacher, input));
        assertEquals(400, error.getStatusCode().value());
        verify(requirementRepo, never()).save(any());
        return error.getReason();
    }

    // ---- creating

    @Test
    void aValidRequirementIsSavedForTheChosenStudents() {
        unitOneHasLessons(lesson(10, UNIT), lesson(11, UNIT), lesson(12, UNIT));

        RequirementView view = service.create(teacher, input(" java:1 ", 2, "2027-01-15", List.of(2L, 1L, 2L)));

        assertEquals(UNIT, view.unit());
        assertEquals(2, view.requiredCount());
        assertEquals("2027-01-15", view.dueDate());
        assertEquals(100L, view.createdBy());
        assertEquals(3, view.lessonCount());
        assertEquals(2, view.studentCount());
        assertEquals(List.of("alex", "blake"), view.students().stream().map(s -> s.uid()).toList());
    }

    @Test
    void aBlankDueDateMeansNone() {
        unitOneHasLessons(lesson(10, UNIT));

        assertNull(service.create(teacher, input(UNIT, 1, " ", List.of(1L))).dueDate());
    }

    @Test
    void aMissingUnitIsRefused() {
        assertEquals("unit is required", refusal(input("", 1, null, List.of(1L))));
        assertEquals("unit is required", refusal(input(null, 1, null, List.of(1L))));
    }

    @Test
    void aUnitWithNoLessonsIsRefused() {
        when(assignmentRepo.findByUnit("java:9")).thenReturn(List.of());

        assertEquals("Unit java:9 has no lessons", refusal(input("java:9", 1, null, List.of(1L))));
    }

    @Test
    void askingForMoreLessonsThanTheUnitHasIsRefused() {
        unitOneHasLessons(lesson(10, UNIT), lesson(11, UNIT));

        assertEquals("requiredCount is 3 but unit java:1 has only 2 lessons",
                refusal(input(UNIT, 3, null, List.of(1L))));
    }

    @Test
    void aCountBelowOneIsRefused() {
        unitOneHasLessons(lesson(10, UNIT));

        assertEquals("requiredCount must be at least 1", refusal(input(UNIT, 0, null, List.of(1L))));
        assertEquals("requiredCount must be at least 1", refusal(input(UNIT, null, null, List.of(1L))));
    }

    @Test
    void anEmptyStudentListIsRefused() {
        unitOneHasLessons(lesson(10, UNIT));

        assertEquals("Choose at least one student", refusal(input(UNIT, 1, null, List.of())));
        assertEquals("Choose at least one student", refusal(input(UNIT, 1, null, null)));
    }

    @Test
    void anUnknownStudentIsRefused() {
        unitOneHasLessons(lesson(10, UNIT));

        assertEquals("Unknown student id(s): 99", refusal(input(UNIT, 1, null, List.of(1L, 99L))));
    }

    @Test
    void aBadDueDateIsRefused() {
        unitOneHasLessons(lesson(10, UNIT));

        assertEquals("dueDate must be a date like 2027-01-15",
                refusal(input(UNIT, 1, "01/15/2027", List.of(1L))));
    }

    @Test
    void aMissingBodyIsRefused() {
        assertTrue(refusal(null).startsWith("Send the requirement as JSON"));
    }

    // ---- changing

    @Test
    void updatingReplacesEveryField() {
        unitOneHasLessons(lesson(10, UNIT), lesson(11, UNIT));
        LessonRequirement stored = stored("r1", 1, alex, blake);

        RequirementView view = service.update("r1", input(UNIT, 2, null, List.of(2L)));

        assertEquals(2, view.requiredCount());
        assertEquals(List.of("blake"), view.students().stream().map(s -> s.uid()).toList());
        assertEquals(100L, stored.getCreatedBy(), "the creator never changes");
    }

    @Test
    void anUnknownRequirementIs404() {
        when(requirementRepo.findById("nope")).thenReturn(Optional.empty());

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> service.delete("nope"));
        assertEquals(404, error.getStatusCode().value());
    }

    // ---- units

    @Test
    void unitsAreListedInReadingOrderWithTheirLessonCounts() {
        when(assignmentRepo.countLessonsByUnit()).thenReturn(List.of(
                new Object[] {"python:3", 5L}, new Object[] {"java:10", 2L},
                new Object[] {"java:2", 4L}, new Object[] {"java:1", 3L}));

        List<UnitView> units = service.units();

        assertEquals(List.of("java:1", "java:2", "java:10", "python:3"), units.stream().map(UnitView::unit).toList());
        assertEquals(3L, units.get(0).lessonCount());
    }

    // ---- progress

    @Test
    void progressCountsSoloAndGroupWorkAndMarksLateLessons() {
        Assignment one = lesson(10, UNIT);
        Assignment two = lesson(11, UNIT);
        unitOneHasLessons(one, two);
        stored("r1", 2, blake, alex).setDueDate("2027-01-15");

        Groups team = new Groups();
        ReflectionTestUtils.setField(team, "id", 50L);
        team.setGroupMembers(new ArrayList<>(List.of(alex, blake)));
        AssignmentSubmission alexSolo = submission(1000L, one, alex);
        AssignmentSubmission teamWork = submission(1001L, two, team);
        when(submissionRepo.findByAssignmentIdIn(anyCollection())).thenReturn(List.of(alexSolo, teamWork));
        when(eventRepo.findBySubmissionIdInAndType(anyCollection(), eq(SubmissionGradeEventEntity.Type.SUBMITTED)))
                .thenReturn(List.of(
                        submitted(1000L, LocalDateTime.of(2027, 1, 10, 9, 0), 1L),
                        submitted(1001L, LocalDateTime.of(2027, 1, 20, 9, 0), 2L)));

        List<ProgressRow> rows = service.progress("r1");

        assertEquals(List.of("alex", "blake"), rows.stream().map(ProgressRow::uid).toList());
        ProgressRow alexRow = rows.get(0);
        assertEquals(2, alexRow.completedCount());
        assertTrue(alexRow.met());
        assertEquals("2027-01-10T09:00", alexRow.lessons().get(0).firstSubmittedAt());
        assertFalse(alexRow.lessons().get(0).late());
        assertTrue(alexRow.lessons().get(1).late());
        ProgressRow blakeRow = rows.get(1);
        assertEquals(1, blakeRow.completedCount());
        assertFalse(blakeRow.met());
        assertEquals("csa/lesson-11", blakeRow.lessons().get(0).contentUrl());
    }

    @Test
    void aSubmissionEventWithoutAnActorGivesNoTime() {
        Assignment one = lesson(10, UNIT);
        unitOneHasLessons(one);
        stored("r1", 1, alex).setDueDate("2027-01-15");
        when(submissionRepo.findByAssignmentIdIn(anyCollection())).thenReturn(List.of(submission(1000L, one, alex)));
        when(eventRepo.findBySubmissionIdInAndType(anyCollection(), eq(SubmissionGradeEventEntity.Type.SUBMITTED)))
                .thenReturn(List.of(submitted(1000L, LocalDateTime.of(2027, 2, 1, 9, 0), null)));

        ProgressRow row = service.progress("r1").get(0);

        assertTrue(row.met());
        assertNull(row.lessons().get(0).firstSubmittedAt());
        assertFalse(row.lessons().get(0).late());
    }

    private LessonRequirement stored(String id, int count, Person... students) {
        LessonRequirement requirement = new LessonRequirement();
        requirement.setId(id);
        requirement.setUnit(UNIT);
        requirement.setRequiredCount(count);
        requirement.setCreatedBy(100L);
        requirement.setCreatedAt(1L);
        requirement.setUpdatedAt(1L);
        requirement.getStudents().addAll(List.of(students));
        when(requirementRepo.findById(id)).thenReturn(Optional.of(requirement));
        return requirement;
    }

    private static AssignmentSubmission submission(Long id, Assignment assignment,
            com.open.spring.mvc.groups.Submitter submitter) {
        AssignmentSubmission submission = new AssignmentSubmission();
        submission.setId(id);
        submission.setAssignment(assignment);
        submission.setSubmitter(submitter);
        return submission;
    }

    private static SubmissionGradeEventEntity submitted(Long submissionId, LocalDateTime at, Long actorId) {
        SubmissionGradeEventEntity event = new SubmissionGradeEventEntity();
        event.setSubmissionId(submissionId);
        event.setRevision(1);
        event.setType(SubmissionGradeEventEntity.Type.SUBMITTED);
        event.setActorId(actorId);
        event.setCreatedAt(at);
        return event;
    }
}

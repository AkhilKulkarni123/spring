package com.open.spring.mvc.lessonrequirements;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.assignments.Assignment;
import com.open.spring.mvc.assignments.AssignmentJpaRepository;
import com.open.spring.mvc.assignments.AssignmentSubmission;
import com.open.spring.mvc.assignments.AssignmentSubmissionJPA;
import com.open.spring.mvc.assignments.AssignmentUnits;
import com.open.spring.mvc.assignments.SubmissionGradeEventEntity;
import com.open.spring.mvc.assignments.SubmissionGradeEventJpaRepository;
import com.open.spring.mvc.groups.Submitter;
import com.open.spring.mvc.lessonrequirements.LessonRequirementRules.Completion;
import com.open.spring.mvc.lessonrequirements.LessonRequirementRules.Lesson;
import com.open.spring.mvc.lessonrequirements.LessonRequirementRules.LessonSubmission;
import com.open.spring.mvc.lessonrequirements.LessonRequirementRules.Rule;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

import lombok.RequiredArgsConstructor;

/**
 * Lesson requirements: teachers assign students "complete any N lessons from unit U" and read who
 * has met it (see LessonRequirementRules for what counts). U is a lesson unit key such as "java:2",
 * which the Pages sync sets on each assignment from the lesson's primary topic and title.
 *
 * Callers are already known to be teachers or admins (LessonRequirementApiRestController). A bad
 * request is refused with a ResponseStatusException whose reason the page shows as it is.
 */
@Service
@RequiredArgsConstructor
public class LessonRequirementService {

    /** POST and PUT body. dueDate is yyyy-MM-dd or blank; studentIds are Person ids. */
    public record RequirementInput(String unit, Integer requiredCount, String dueDate, List<Long> studentIds) {
    }

    public record StudentView(Long id, String uid, String name) {
    }

    public record RequirementView(String id, String unit, int requiredCount, String dueDate,
            Long createdBy, long createdAt, long updatedAt, int lessonCount, int studentCount,
            List<StudentView> students) {
    }

    public record UnitView(String unit, long lessonCount) {
    }

    public record LessonView(Long assignmentId, String name, String contentUrl, String firstSubmittedAt,
            boolean late) {
    }

    public record ProgressRow(Long personId, String uid, String name, int completedCount, int requiredCount,
            boolean met, List<LessonView> lessons) {
    }

    /** A request that passed every check, ready to store. */
    private record Checked(String unit, int requiredCount, LocalDate dueDate, List<Person> students) {
    }

    private final LessonRequirementJpaRepository requirementRepo;
    private final AssignmentJpaRepository assignmentRepo;
    private final AssignmentSubmissionJPA submissionRepo;
    private final SubmissionGradeEventJpaRepository eventRepo;
    private final PersonJpaRepository personRepo;

    @Transactional(readOnly = true)
    public List<RequirementView> list() {
        return requirementRepo.findAllByOrderByCreatedAtDesc().stream().map(this::viewOf).toList();
    }

    @Transactional
    public RequirementView create(Person teacher, RequirementInput input) {
        Checked checked = check(input);
        LessonRequirement requirement = new LessonRequirement();
        requirement.setId(UUID.randomUUID().toString());
        requirement.setCreatedBy(teacher.getId());
        requirement.setCreatedAt(System.currentTimeMillis());
        apply(requirement, checked);
        return viewOf(requirementRepo.save(requirement));
    }

    @Transactional
    public RequirementView update(String id, RequirementInput input) {
        LessonRequirement requirement = find(id);
        apply(requirement, check(input));
        return viewOf(requirementRepo.save(requirement));
    }

    @Transactional
    public void delete(String id) {
        requirementRepo.delete(find(id));
    }

    /** The units that have lessons, in reading order, so the page offers only real choices. */
    @Transactional(readOnly = true)
    public List<UnitView> units() {
        return assignmentRepo.countLessonsByUnit().stream()
                .map(row -> new UnitView((String) row[0], ((Number) row[1]).longValue()))
                .sorted(Comparator.comparing(UnitView::unit, LessonRequirementRules.UNIT_ORDER))
                .toList();
    }

    /** Each assigned student's standing, by name. */
    @Transactional(readOnly = true)
    public List<ProgressRow> progress(String id) {
        LessonRequirement requirement = find(id);
        Rule rule = new Rule(requirement.getUnit(), requirement.getRequiredCount(),
                requirement.getDueDate() == null ? null : LocalDate.parse(requirement.getDueDate()));
        List<LessonSubmission> submissions = lessonSubmissions(requirement.getUnit());
        return requirement.getStudents().stream()
                .sorted(Comparator.comparing(Person::getName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .map(student -> rowOf(student, LessonRequirementRules.completion(rule, student.getId(), submissions)))
                .toList();
    }

    // ---- reading

    private LessonRequirement find(String id) {
        return requirementRepo.findById(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No lesson requirement " + id));
    }

    private List<LessonSubmission> lessonSubmissions(String unit) {
        Map<Long, Lesson> lessons = assignmentRepo.findByUnit(unit).stream()
                .collect(Collectors.toMap(Assignment::getId, this::lessonOf));
        if (lessons.isEmpty()) {
            return List.of();
        }
        List<AssignmentSubmission> rows = submissionRepo.findByAssignmentIdIn(lessons.keySet());
        Map<Long, LocalDateTime> firstSubmitted = firstSubmittedTimes(
                rows.stream().map(AssignmentSubmission::getId).toList());
        List<LessonSubmission> submissions = new ArrayList<>();
        for (AssignmentSubmission row : rows) {
            Lesson lesson = row.getAssignment() == null ? null : lessons.get(row.getAssignment().getId());
            if (lesson != null) {
                submissions.add(new LessonSubmission(lesson, memberIds(row.getSubmitter()),
                        firstSubmitted.get(row.getId())));
            }
        }
        return submissions;
    }

    private Lesson lessonOf(Assignment assignment) {
        return new Lesson(assignment.getId(), assignment.getName(), assignment.getContentUrl(), assignment.getUnit());
    }

    /**
     * When each submission was first submitted. A SUBMITTED event with no actor was recorded later,
     * by the first revision (see AssignmentSubmissionHistoryService), so its time is not the
     * submission's; such submissions, and those from before the event log, have no time.
     */
    private Map<Long, LocalDateTime> firstSubmittedTimes(Collection<Long> submissionIds) {
        Map<Long, LocalDateTime> times = new HashMap<>();
        if (submissionIds.isEmpty()) {
            return times;
        }
        for (SubmissionGradeEventEntity event : eventRepo.findBySubmissionIdInAndType(
                submissionIds, SubmissionGradeEventEntity.Type.SUBMITTED)) {
            if (event.getActorId() != null && event.getCreatedAt() != null) {
                times.merge(event.getSubmissionId(), event.getCreatedAt(),
                        (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        return times;
    }

    private static Set<Long> memberIds(Submitter submitter) {
        if (submitter == null) {
            return Set.of();
        }
        return submitter.getMembers().stream().filter(Objects::nonNull).map(Person::getId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
    }

    private static ProgressRow rowOf(Person student, Completion completion) {
        List<LessonView> lessons = completion.lessons().stream()
                .map(lesson -> new LessonView(lesson.assignmentId(), lesson.name(), lesson.contentUrl(),
                        lesson.firstSubmittedAt() == null ? null : lesson.firstSubmittedAt().toString(), lesson.late()))
                .toList();
        return new ProgressRow(student.getId(), student.getUid(), student.getName(), completion.completedCount(),
                completion.requiredCount(), completion.met(), lessons);
    }

    private RequirementView viewOf(LessonRequirement requirement) {
        List<StudentView> students = requirement.getStudents().stream()
                .map(student -> new StudentView(student.getId(), student.getUid(), student.getName()))
                .sorted(Comparator.comparing(StudentView::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .toList();
        int lessonCount = assignmentRepo.findByUnit(requirement.getUnit()).size();
        return new RequirementView(requirement.getId(), requirement.getUnit(),
                requirement.getRequiredCount(), requirement.getDueDate(), requirement.getCreatedBy(),
                requirement.getCreatedAt(), requirement.getUpdatedAt(), lessonCount, students.size(), students);
    }

    // ---- checking a request: the first problem is refused with a 400 that names it

    private Checked check(RequirementInput input) {
        if (input == null) {
            throw badRequest("Send the requirement as JSON: unit, requiredCount, dueDate, studentIds");
        }
        String unit = checkUnit(input.unit());
        int lessonCount = assignmentRepo.findByUnit(unit).size();
        if (lessonCount == 0) {
            throw badRequest("Unit " + unit + " has no lessons");
        }
        Integer requiredCount = input.requiredCount();
        if (requiredCount == null || requiredCount < 1) {
            throw badRequest("requiredCount must be at least 1");
        }
        if (requiredCount > lessonCount) {
            throw badRequest("requiredCount is " + requiredCount + " but unit " + unit
                    + " has only " + lessonCount + (lessonCount == 1 ? " lesson" : " lessons"));
        }
        return new Checked(unit, requiredCount, checkDueDate(input.dueDate()),
                checkStudents(input.studentIds()));
    }

    private static String checkUnit(String raw) {
        try {
            String unit = AssignmentUnits.normalize(raw);
            if (unit == null) {
                throw badRequest("unit is required");
            }
            return unit;
        } catch (IllegalArgumentException e) {
            throw badRequest(e.getMessage());
        }
    }

    private static LocalDate checkDueDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw badRequest("dueDate must be a date like 2027-01-15");
        }
    }

    private List<Person> checkStudents(List<Long> rawIds) {
        Set<Long> ids = rawIds == null ? Set.of()
                : rawIds.stream().filter(Objects::nonNull).collect(Collectors.toCollection(LinkedHashSet::new));
        if (ids.isEmpty()) {
            throw badRequest("Choose at least one student");
        }
        Map<Long, Person> found = personRepo.findAllById(ids).stream()
                .collect(Collectors.toMap(Person::getId, Function.identity()));
        List<Long> unknown = ids.stream().filter(id -> !found.containsKey(id)).toList();
        if (!unknown.isEmpty()) {
            throw badRequest("Unknown student id(s): "
                    + unknown.stream().map(String::valueOf).collect(Collectors.joining(", ")));
        }
        return ids.stream().map(found::get).toList();
    }

    private static void apply(LessonRequirement requirement, Checked checked) {
        requirement.setUnit(checked.unit());
        requirement.setRequiredCount(checked.requiredCount());
        requirement.setDueDate(checked.dueDate() == null ? null : checked.dueDate().toString());
        requirement.getStudents().clear();
        requirement.getStudents().addAll(checked.students());
        requirement.setUpdatedAt(System.currentTimeMillis());
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}

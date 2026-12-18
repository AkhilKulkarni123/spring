package com.open.spring.mvc.lessonrequirements;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.open.spring.mvc.assignments.Assignment;
import com.open.spring.mvc.assignments.AssignmentAuthorizationService;
import com.open.spring.mvc.assignments.AssignmentCourseSyncService;
import com.open.spring.mvc.assignments.AssignmentJpaRepository;
import com.open.spring.mvc.assignments.AssignmentSubmission;
import com.open.spring.mvc.assignments.AssignmentSubmissionJPA;
import com.open.spring.mvc.assignments.SubmissionGradeEventJpaRepository;
import com.open.spring.mvc.assignments.SubmissionGradingService;
import com.open.spring.mvc.groups.CourseGroupProperties;
import com.open.spring.mvc.groups.Groups;
import com.open.spring.mvc.groups.GroupsJpaRepository;
import com.open.spring.mvc.groups.Submitter;
import com.open.spring.mvc.lessonrequirements.LessonRequirementService.ProgressRow;
import com.open.spring.mvc.lessonrequirements.LessonRequirementService.RequirementInput;
import com.open.spring.mvc.lessonrequirements.LessonRequirementService.RequirementView;
import com.open.spring.mvc.lessonrequirements.LessonRequirementService.UnitView;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;
import com.open.spring.mvc.person.PersonRole;
import com.open.spring.mvc.person.PersonRoleJpaRepository;

/**
 * The unit queries, the students join table and progress against a real SQLite
 * database. Runs outside a test transaction so each write commits, as in production.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({LessonRequirementService.class, AssignmentCourseSyncService.class, SubmissionGradingService.class,
        AssignmentAuthorizationService.class, LessonRequirementPersistenceTest.Courses.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class LessonRequirementPersistenceTest {

    private static final Path DATABASE = createDatabaseFile();

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DATABASE + "?journal_mode=WAL");
        registry.add("spring.datasource.driver-class-name", () -> "org.sqlite.JDBC");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.community.dialect.SQLiteDialect");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "create");
    }

    private static Path createDatabaseFile() {
        try {
            return Files.createTempFile("lesson-requirement-test", ".db");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void deleteDatabase() throws IOException {
        Files.deleteIfExists(DATABASE);
        Files.deleteIfExists(Path.of(DATABASE + "-wal"));
        Files.deleteIfExists(Path.of(DATABASE + "-shm"));
    }

    @TestConfiguration
    static class Courses {
        @Bean
        CourseGroupProperties courseGroupProperties() {
            CourseGroupProperties courses = new CourseGroupProperties();
            courses.setClassGroups(List.of("CSA", "CSP"));
            return courses;
        }
    }

    @Autowired private LessonRequirementService service;
    @Autowired private LessonRequirementJpaRepository requirementRepo;
    @Autowired private SubmissionGradingService gradingService;
    @Autowired private AssignmentJpaRepository assignmentRepo;
    @Autowired private AssignmentSubmissionJPA submissionRepo;
    @Autowired private SubmissionGradeEventJpaRepository eventRepo;
    @Autowired private GroupsJpaRepository groupsRepo;
    @Autowired private PersonJpaRepository personRepo;
    @Autowired private PersonRoleJpaRepository roleRepo;

    private Person teacher;
    private Person alex;
    private Person blake;
    private Groups csa;
    private Groups csp;

    @BeforeEach
    void setUp() {
        requirementRepo.deleteAll();
        eventRepo.deleteAll();
        submissionRepo.deleteAll();
        assignmentRepo.deleteAll();
        teacher = account("mort", "Mort Teacher", "ROLE_TEACHER");
        alex = account("alex", "Alex Student", "ROLE_STUDENT");
        blake = account("blake", "Blake Student", "ROLE_STUDENT");
        csa = courseGroup("CSA");
        csp = courseGroup("CSP");
    }

    private Person account(String uid, String name, String role) {
        Person existing = personRepo.findByUid(uid);
        if (existing != null) {
            return existing;
        }
        if (roleRepo.findByName(role) == null) {
            roleRepo.save(new PersonRole(role));
        }
        return personRepo.save(new Person(uid + "@example.com", uid, "password", "sid-" + uid, name, null, false, role));
    }

    private Groups courseGroup(String name) {
        return groupsRepo.findByName(name).orElseGet(() -> groupsRepo.save(new Groups(name, "1", name, new ArrayList<>())));
    }

    private Assignment lesson(String name, String unit, Groups... courses) {
        Assignment assignment = new Assignment(name, "auto-created", null, 1.0, "01/15/2027", "link");
        assignment.setContentUrl("lessons/" + name);
        assignment.setUnit(unit);
        assignment.getCourseGroups().addAll(List.of(courses));
        return assignmentRepo.save(assignment);
    }

    private void submit(Assignment lesson, Submitter submitter, Person by) {
        Map<String, Object> content = new HashMap<>(Map.of("type", "link", "url", "https://example.com", "notes", ""));
        gradingService.submit(new AssignmentSubmission(lesson, submitter, content, "work", false), by);
    }

    @Test
    void unitsCountEveryLessonWithThatUnitWhateverItsCourses() {
        lesson("one", "java:1", csa);
        lesson("two", "java:1", csa, csp);
        lesson("unplaced", "java:1");
        lesson("three", "java:10", csa);
        lesson("python", "python:3", csp);
        lesson("no-unit", null, csa);

        List<UnitView> units = service.units();

        assertEquals(List.of(new UnitView("java:1", 3), new UnitView("java:10", 1), new UnitView("python:3", 1)),
                units);
    }

    @Test
    void progressReadsSoloAndGroupSubmissionsFromTheDatabase() {
        Assignment one = lesson("one", "java:1", csa);
        // Not placed in any course's weeks, as many unit lessons are: it still counts.
        Assignment two = lesson("two", "java:1");
        Assignment otherUnit = lesson("other", "java:2", csa);
        // Saved empty first: a new group persists its members, and these people already exist.
        Groups team = groupsRepo.save(new Groups("Team A", "1", "CSA", new ArrayList<>()));
        team.getGroupMembers().addAll(List.of(alex, blake));
        team = groupsRepo.save(team);
        submit(one, alex, alex);
        submit(two, team, blake);
        submit(otherUnit, alex, alex);

        RequirementView created = service.create(teacher,
                new RequirementInput("java:1", 2, null, List.of(blake.getId(), alex.getId())));
        List<ProgressRow> rows = service.progress(created.id());

        assertEquals(2, created.lessonCount());
        assertEquals(List.of("alex", "blake"), rows.stream().map(ProgressRow::uid).toList());
        assertEquals(2, rows.get(0).completedCount());
        assertTrue(rows.get(0).met());
        assertNotNull(rows.get(0).lessons().get(0).firstSubmittedAt(), "the submit event gives the time");
        assertEquals(1, rows.get(1).completedCount());
        assertFalse(rows.get(1).met());
    }

    @Test
    void updatingAndDeletingChangeTheStoredStudents() {
        lesson("one", "java:1", csa);
        RequirementView created = service.create(teacher,
                new RequirementInput("java:1", 1, "2027-01-15", List.of(alex.getId(), blake.getId())));

        RequirementView updated = service.update(created.id(),
                new RequirementInput("java:1", 1, null, List.of(blake.getId())));

        assertEquals(List.of("blake"), updated.students().stream().map(s -> s.uid()).toList());
        assertEquals(1, service.list().size());
        service.delete(created.id());
        assertTrue(service.list().isEmpty());
    }
}

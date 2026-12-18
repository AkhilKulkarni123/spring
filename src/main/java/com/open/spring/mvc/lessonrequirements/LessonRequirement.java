package com.open.spring.mvc.lessonrequirements;

import java.util.ArrayList;
import java.util.List;

import com.open.spring.mvc.person.Person;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * "Complete any requiredCount lessons from unit": one row of lesson_requirement,
 * assigned to the students in lesson_requirement_students.
 *
 * Like lesson feedback, the id is a UUID set in Java and times are epoch milliseconds, so the
 * table needs nothing database-specific. Changed only through LessonRequirementService; the
 * tables are initialized by LessonRequirementTableInitializer (ddl-auto is none). Not @Data:
 * Person has identity equality, so whole-entity equals would be unreliable and load the students.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "lesson_requirement")
public class LessonRequirement {

    @Id
    private String id;

    /** Matches Assignment.unit, as normalized by AssignmentUnits: a unit key such as "java:2". */
    @Column(nullable = false)
    private String unit;

    @Column(nullable = false)
    private Integer requiredCount;

    /** ISO date (yyyy-MM-dd), or null for no due date. */
    private String dueDate;

    /** Person id of the teacher who created it. */
    @Column(nullable = false)
    private Long createdBy;

    @Column(nullable = false)
    private Long createdAt;

    @Column(nullable = false)
    private Long updatedAt;

    @ManyToMany
    @JoinTable(
        name = "lesson_requirement_students",
        joinColumns = @JoinColumn(name = "requirement_id"),
        inverseJoinColumns = @JoinColumn(name = "person_id")
    )
    private List<Person> students = new ArrayList<>();
}

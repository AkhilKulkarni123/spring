package com.open.spring.mvc.lessonrequirements;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Initializes the lesson_requirement and lesson_requirement_students tables for databases managed
 * with ddl-auto=none.
 *
 * It only creates missing tables; existing tables and rows are never changed. The columns match the
 * names Hibernate maps LessonRequirement's fields to.
 */
@Component
@RequiredArgsConstructor
public class LessonRequirementTableInitializer {

    static final String TABLE = "lesson_requirement";
    static final String STUDENTS_TABLE = "lesson_requirement_students";

    private static final Logger logger = LoggerFactory.getLogger(LessonRequirementTableInitializer.class);

    private final JdbcTemplate jdbcTemplate;

    @Bean
    public ApplicationRunner migrateLessonRequirements() {
        return args -> initialize();
    }

    void initialize() {
        try {
            // Unquoted lowercase names and plain types so the same statements run on SQLite and MySQL.
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                    + "id varchar(36) NOT NULL PRIMARY KEY, "
                    + "unit varchar(255) NOT NULL, "
                    + "required_count integer NOT NULL, "
                    + "due_date varchar(10), "
                    + "created_by bigint NOT NULL, "
                    + "created_at bigint NOT NULL, "
                    + "updated_at bigint NOT NULL)");
            // No foreign keys, like the other join tables here (assignment_creators): a constraint on
            // person would make this CREATE fail on a MySQL table whose id type differs.
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + STUDENTS_TABLE + " ("
                    + "requirement_id varchar(36) NOT NULL, "
                    + "person_id bigint NOT NULL, "
                    + "PRIMARY KEY (requirement_id, person_id))");
        } catch (DataAccessException e) {
            logger.warn("Could not create the {} tables: {}", TABLE, e.getMessage());
        }
    }
}

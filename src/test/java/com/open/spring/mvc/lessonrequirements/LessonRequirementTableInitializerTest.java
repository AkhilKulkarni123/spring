package com.open.spring.mvc.lessonrequirements;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** Runs the initializer against a real in-memory SQLite database. */
class LessonRequirementTableInitializerTest {

    private SingleConnectionDataSource dataSource;
    private JdbcTemplate jdbc;
    private LessonRequirementTableInitializer initializer;

    @BeforeEach
    void setUp() {
        dataSource = new SingleConnectionDataSource("jdbc:sqlite::memory:", true);
        jdbc = new JdbcTemplate(dataSource);
        initializer = new LessonRequirementTableInitializer(jdbc);
    }

    @AfterEach
    void tearDown() {
        dataSource.destroy();
    }

    private List<String> columns(String table) {
        return jdbc.queryForList("SELECT name FROM pragma_table_info('" + table + "')", String.class);
    }

    @Test
    void createsBothTablesWithEveryEntityColumn() {
        initializer.initialize();

        assertEquals(List.of("id", "unit", "required_count", "due_date", "created_by", "created_at",
                "updated_at"), columns("lesson_requirement"));
        assertEquals(List.of("requirement_id", "person_id"), columns("lesson_requirement_students"));
    }

    @Test
    void runningAgainKeepsExistingRows() {
        initializer.initialize();
        jdbc.update("INSERT INTO lesson_requirement VALUES ('a', 'java:1', 3, NULL, 100, 1, 1)");
        jdbc.update("INSERT INTO lesson_requirement_students VALUES ('a', 7)");

        initializer.initialize();

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM lesson_requirement", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM lesson_requirement_students", Integer.class));
    }

    @Test
    void aStudentIsAssignedARequirementOnce() {
        initializer.initialize();
        jdbc.update("INSERT INTO lesson_requirement_students VALUES ('a', 7)");

        assertThrows(DataAccessException.class,
                () -> jdbc.update("INSERT INTO lesson_requirement_students VALUES ('a', 7)"));
    }
}

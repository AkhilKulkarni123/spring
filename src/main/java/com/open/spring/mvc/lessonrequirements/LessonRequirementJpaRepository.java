package com.open.spring.mvc.lessonrequirements;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface LessonRequirementJpaRepository extends JpaRepository<LessonRequirement, String> {
    /** Newest first, as the teacher's list shows them. */
    List<LessonRequirement> findAllByOrderByCreatedAtDesc();
}

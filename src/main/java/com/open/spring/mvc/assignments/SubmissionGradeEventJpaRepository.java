package com.open.spring.mvc.assignments;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface SubmissionGradeEventJpaRepository extends JpaRepository<SubmissionGradeEventEntity, Long> {
    List<SubmissionGradeEventEntity> findBySubmissionIdOrderByIdAsc(Long submissionId);

    /**
     * Rows of submissionId, revision, type, actorId and createdAt for these submissions' events of
     * the given types, oldest first. Leaves out content, which can be large, for list views.
     */
    @Query("SELECT e.submissionId, e.revision, e.type, e.actorId, e.createdAt FROM SubmissionGradeEventEntity e "
            + "WHERE e.submissionId IN :submissionIds AND e.type IN :types ORDER BY e.id")
    List<Object[]> findTimelineRows(@Param("submissionIds") Collection<Long> submissionIds,
            @Param("types") Collection<SubmissionGradeEventEntity.Type> types);

    /** One kind of event for many submissions, such as when each was first submitted. */
    List<SubmissionGradeEventEntity> findBySubmissionIdInAndType(Collection<Long> submissionIds,
            SubmissionGradeEventEntity.Type type);
}

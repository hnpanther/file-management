package com.hnp.filemanagement.task.persistence;

import com.hnp.filemanagement.task.domain.WorkTask;
import com.hnp.filemanagement.task.domain.WorkTaskStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WorkTaskRepository extends JpaRepository<WorkTask, Integer> {

    Optional<WorkTask> findByExternalId(String externalId);

    List<WorkTask> findBySubjectTypeAndSubjectIdOrderByIdAsc(String subjectType, int subjectId);

    @Query("""
            SELECT t FROM WorkTask t
            WHERE t.assigneeUserId = :userId
               OR t.verifierUserId = :userId
               OR EXISTS (SELECT d FROM WorkTaskDelegation d WHERE d.taskId = t.id AND d.toUserId = :userId AND d.active = true)
            ORDER BY t.currentDueAt ASC NULLS LAST, t.id DESC
            """)
    List<WorkTask> findInboxForUser(@Param("userId") int userId);

    long countBySubjectTypeAndSubjectIdAndStatusNotIn(String subjectType, int subjectId, Collection<WorkTaskStatus> statuses);

    long countBySubjectTypeAndSubjectId(String subjectType, int subjectId);
}

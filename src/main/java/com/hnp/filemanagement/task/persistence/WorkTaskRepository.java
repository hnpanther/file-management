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
            WHERE (t.status = SUBMITTED AND t.verifierUserId = :userId)
               OR (t.status IN (OPEN, IN_PROGRESS, RETURNED) AND (t.assigneeUserId = :userId
                   OR EXISTS (SELECT d FROM WorkTaskDelegation d WHERE d.taskId = t.id
                              AND d.toUserId = :userId AND d.active = true)))
            ORDER BY t.currentDueAt ASC NULLS LAST, t.id DESC
            """)
    List<WorkTask> findInboxForUser(@Param("userId") int userId);

    interface KindCount {
        String getKind();
        long getTotal();
    }

    /** {@link #findInboxForUser} as counts by kind - the navigation bar asks on every page. */
    @Query("""
            SELECT t.kind AS kind, COUNT(t) AS total FROM WorkTask t
            WHERE (t.status = SUBMITTED AND t.verifierUserId = :userId)
               OR (t.status IN (OPEN, IN_PROGRESS, RETURNED) AND (t.assigneeUserId = :userId
                   OR EXISTS (SELECT d FROM WorkTaskDelegation d WHERE d.taskId = t.id
                              AND d.toUserId = :userId AND d.active = true)))
            GROUP BY t.kind
            """)
    List<KindCount> countInboxByKind(@Param("userId") int userId);

    @Query("""
            select t from WorkTask t where t.assigneeUserId = :userId
              and t.subjectType = 'CONTROLLED_DOCUMENT' and t.kind in ('DOCUMENT_IMS_CHECK','DOCUMENT_FINALIZE')
              and t.status = com.hnp.filemanagement.task.domain.WorkTaskStatus.OPEN
            """)
    List<WorkTask> openDocumentPools(int userId);

    @Query("""
            select t from WorkTask t
            where t.subjectType <> 'CONTROLLED_DOCUMENT'
              and (t.submittedByUserId = :userId or t.verifiedByUserId = :userId)
            order by t.updatedAt desc, t.id desc
            """)
    List<WorkTask> recentActions(int userId, org.springframework.data.domain.Pageable pageable);

    long countBySubjectTypeAndSubjectIdAndStatusNotIn(String subjectType, int subjectId, Collection<WorkTaskStatus> statuses);

    long countBySubjectTypeAndSubjectId(String subjectType, int subjectId);
}

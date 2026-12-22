package com.hnp.filemanagement.task.persistence;

import com.hnp.filemanagement.task.domain.WorkTaskExtension;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface WorkTaskExtensionRepository extends JpaRepository<WorkTaskExtension, Integer> {
    List<WorkTaskExtension> findByTaskIdOrderByCreatedAtDesc(int taskId);

    /** Locked, so of two people deciding one request the second finds it decided. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM WorkTaskExtension e WHERE e.id = :id AND e.taskId = :taskId")
    Optional<WorkTaskExtension> findForDecision(int id, int taskId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM WorkTaskExtension e WHERE e.taskId = :taskId AND e.status = 'PENDING' ORDER BY e.id")
    List<WorkTaskExtension> findPendingOfTask(int taskId);

    /** The requests still waiting, of tasks still open, the oldest first. */
    @Query("""
            SELECT e FROM WorkTaskExtension e JOIN WorkTask t ON t.id = e.taskId
            WHERE e.status = 'PENDING' AND t.status NOT IN (VERIFIED, CANCELLED)
            ORDER BY e.createdAt, e.id
            """)
    List<WorkTaskExtension> findAwaitingDecision();
}

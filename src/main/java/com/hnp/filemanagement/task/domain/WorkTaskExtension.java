package com.hnp.filemanagement.task.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Audit record of a deadline extension request/decision on a {@link WorkTask}.
 * {@link WorkTask#getOriginalDueAt()} is never mutated; approved extensions update only {@code currentDueAt}.
 */
@Entity
@Table(name = "work_task_extension")
@Getter
@Setter
public class WorkTaskExtension extends AbstractEntity {

    @Column(name = "task_id", nullable = false)
    private Integer taskId;

    @Column(name = "previous_due_at")
    private Instant previousDueAt;

    @Column(name = "requested_due_at", nullable = false)
    private Instant requestedDueAt;

    @Column(name = "reason", nullable = false, length = 1000)
    private String reason;

    /** PENDING, APPROVED, REJECTED, or SUPERSEDED: a later request, a deadline moved meanwhile or the end of the task settled it. */
    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "requested_by_user_id", nullable = false)
    private Integer requestedByUserId;

    @Column(name = "decided_by_user_id")
    private Integer decidedByUserId;

    @Column(name = "decision_note", length = 1000)
    private String decisionNote;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "decided_at")
    private Instant decidedAt;
}

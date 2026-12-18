package com.hnp.filemanagement.task.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Delegation trail for a {@link WorkTask}: when a delegate acts, they act in their own identity
 * "for" the original assignee (roadmap 8.15).
 */
@Entity
@Table(name = "work_task_delegation")
@Getter
@Setter
public class WorkTaskDelegation extends AbstractEntity {

    @Column(name = "task_id", nullable = false)
    private Integer taskId;

    @Column(name = "from_user_id", nullable = false)
    private Integer fromUserId;

    @Column(name = "to_user_id", nullable = false)
    private Integer toUserId;

    @Column(name = "reason", length = 1000)
    private String reason;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_by_user_id", nullable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

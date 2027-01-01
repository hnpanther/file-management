package com.hnp.filemanagement.doccontrol.document.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * One approval step within a controlled document revision's review cycle (ISO 9001 §7.5).
 *
 * <p>Lifecycle: {@code PENDING → APPROVED | RETURNED | REPLACED | REMOVED}. Steps are never
 * hard-deleted when an approver leaves or is replaced mid-cycle; instead the original row is
 * transitioned to {@code REPLACED} or {@code REMOVED} with its reason so the approval trail stays
 * audit-complete.
 */
@Entity
@Table(name = "controlled_document_approval_step")
@Getter
@Setter
public class ControlledDocumentApprovalStep extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "revision_id", nullable = false)
    private Integer revisionId;

    @Column(name = "review_cycle", nullable = false)
    private int reviewCycle = 1;

    @Column(name = "step_order", nullable = false)
    private int stepOrder = 1;

    /** 1-based stage index: in SEQUENTIAL mode, stage N+1 activates only after stage N completes. */
    @Column(name = "stage_number", nullable = false)
    private int stageNumber = 1;

    /** Stage completion rule: ALL (every active approver in stage must approve) or ANY (first approval completes stage). */
    @Column(name = "stage_rule", nullable = false, length = 16)
    private String stageRule = "ALL";

    @Column(name = "role_label", nullable = false, length = 120)
    private String roleLabel;

    @Column(name = "approver_user_id", nullable = false)
    private Integer approverUserId;

    /** WAITING, PENDING, APPROVED, RETURNED, SKIPPED, REPLACED, REMOVED */
    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "decision_comment", length = 2000)
    private String decisionComment;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by_user_id")
    private Integer decidedByUserId;

    @Column(name = "replaced_by_user_id")
    private Integer replacedByUserId;

    @Column(name = "change_reason", length = 1000)
    private String changeReason;

    @Column(name = "work_task_id")
    private Integer workTaskId;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}

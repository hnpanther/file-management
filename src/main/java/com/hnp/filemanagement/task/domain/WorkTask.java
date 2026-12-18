package com.hnp.filemanagement.task.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Unified work task shared by IMS (CAPA actions, verifications, document reviews) and future
 * approval workflows (roadmap 8.15 WF-03..11).
 *
 * <p>Uses optimistic locking ({@link #version}) and preserves {@link #originalDueAt} forever while
 * recording approved deadline extensions on {@link #currentDueAt}.
 */
@Entity
@Table(name = "work_task")
@Getter
@Setter
public class WorkTask extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "subject_type", nullable = false, length = 50)
    private String subjectType;

    @Column(name = "subject_id", nullable = false)
    private Integer subjectId;

    @Column(name = "org_unit_id")
    private Integer orgUnitId;

    @Column(name = "kind", nullable = false, length = 50)
    private String kind;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    @Column(name = "description", length = 2000)
    private String description;

    @Column(name = "assignee_user_id")
    private Integer assigneeUserId;

    @Column(name = "assignee_role_id")
    private Integer assigneeRoleId;

    @Column(name = "verifier_user_id")
    private Integer verifierUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private WorkTaskStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 16)
    private WorkTaskPriority priority = WorkTaskPriority.MEDIUM;

    @Column(name = "original_due_at")
    private Instant originalDueAt;

    @Column(name = "current_due_at")
    private Instant currentDueAt;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "submitted_by_user_id")
    private Integer submittedByUserId;

    @Column(name = "submission_note", length = 2000)
    private String submissionNote;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "verified_by_user_id")
    private Integer verifiedByUserId;

    @Column(name = "verification_note", length = 2000)
    private String verificationNote;

    @Version
    @Column(name = "version", nullable = false)
    private int version;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}

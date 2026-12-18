package com.hnp.filemanagement.ims.capa.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/** Effectiveness assessment round on an {@link ImsActionCase}; prior rounds are preserved upon reopening. */
@Entity
@Table(name = "ims_effectiveness_assessment")
@Getter
@Setter
public class ImsEffectivenessAssessment extends AbstractEntity {

    @Column(name = "action_case_id", nullable = false)
    private Integer actionCaseId;

    @Column(name = "round_number", nullable = false)
    private int roundNumber;

    @Column(name = "due_date")
    private LocalDate dueDate;

    @Column(name = "criteria", length = 2000)
    private String criteria;

    /** PENDING, EFFECTIVE, INEFFECTIVE, NEEDS_REVIEW */
    @Column(name = "decision", nullable = false, length = 24)
    private String decision;

    @Column(name = "score_percent")
    private Integer scorePercent;

    @Column(name = "assessor_user_id", nullable = false)
    private Integer assessorUserId;

    @Column(name = "notes", length = 2000)
    private String notes;

    @Column(name = "assessed_at")
    private Instant assessedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

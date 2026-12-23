package com.hnp.filemanagement.ims.capa.domain;

import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsSearchKey;
import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/**
 * ISO 9001 §10.2 Corrective Action & Improvement (CAPA) Case (roadmap 8.17).
 *
 * <p>Lifecycle (SRS §7.4):
 * {@code DRAFT → SUBMITTED → UNDER_REVIEW → ACTION_REQUIRED (or DEFERRED / NO_ACTION_REQUIRED) →
 * IN_PROGRESS → PENDING_VERIFICATION → PENDING_EFFECTIVENESS → CLOSED}, plus
 * {@code REOPENED → ACTION_REQUIRED}.
 */
@Entity
@Table(name = "ims_action_case")
@Getter
@Setter
public class ImsActionCase extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    /** NONCONFORMITY, IMPROVEMENT */
    @Column(name = "case_type", nullable = false, length = 32)
    private String caseType;

    /** MAJ, MIN, NONE */
    @Column(name = "severity", nullable = false, length = 16)
    private String severity = "NONE";

    /** LOW, MEDIUM, HIGH, CRITICAL */
    @Column(name = "priority", nullable = false, length = 16)
    private String priority = "MEDIUM";

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    /** The code and the title as the list's search compares them; written with either of them, never by itself. */
    @Setter(AccessLevel.NONE)
    @Column(name = "search_key", nullable = false)
    private String searchKey;

    @Column(name = "problem_statement", nullable = false, length = 4000)
    private String problemStatement;

    @Column(name = "immediate_correction", length = 2000)
    private String immediateCorrection;

    @Column(name = "owner_unit_id")
    private Integer ownerUnitId;

    @Column(name = "owner_user_id", nullable = false)
    private Integer ownerUserId;

    @Column(name = "review_decision", length = 32)
    private String reviewDecision;

    @Column(name = "review_note", length = 1000)
    private String reviewNote;

    @Column(name = "moc_required", nullable = false)
    private boolean mocRequired;

    @Column(name = "effectiveness_criteria", length = 2000)
    private String effectivenessCriteria;

    @Column(name = "due_date")
    private LocalDate dueDate;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Enumerated(EnumType.STRING)
    @Column(name = "confidentiality", nullable = false, length = 32)
    private ImsConfidentiality confidentiality = ImsConfidentiality.ORDINARY;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "closed_by_user_id")
    private Integer closedByUserId;

    @Version
    @Column(name = "version", nullable = false)
    private int version;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    public void setCode(String code) {
        this.code = code;
        this.searchKey = ImsSearchKey.of(code, title);
    }

    public void setTitle(String title) {
        this.title = title;
        this.searchKey = ImsSearchKey.of(code, title);
    }
}

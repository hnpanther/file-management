package com.hnp.filemanagement.ims.audit.domain;

import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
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
 * Audit Finding (roadmap 8.16): {@code MAJ}, {@code MIN}, {@code OFI}, {@code PO}, {@code REFERENCE}.
 * {@code REFERENCE} is never counted as a nonconformity.
 */
@Entity
@Table(name = "ims_finding")
@Getter
@Setter
public class ImsFinding extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "session_id", nullable = false)
    private Integer sessionId;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    /** MAJ, MIN, OFI, PO, REFERENCE */
    @Column(name = "finding_type", nullable = false, length = 20)
    private String findingType;

    @Column(name = "audited_unit_id")
    private Integer auditedUnitId;

    @Column(name = "edition_id")
    private Integer editionId;

    @Column(name = "clause_id")
    private Integer clauseId;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    @Column(name = "description", nullable = false, length = 4000)
    private String description;

    @Column(name = "requirement_text", length = 2000)
    private String requirementText;

    @Column(name = "objective_evidence", length = 2000)
    private String objectiveEvidence;

    /** DRAFT, SUBMITTED, APPROVED, RETURNED, WITHDRAWN */
    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Enumerated(EnumType.STRING)
    @Column(name = "confidentiality", nullable = false, length = 32)
    private ImsConfidentiality confidentiality = ImsConfidentiality.ORDINARY;

    @Column(name = "reviewer_user_id")
    private Integer reviewerUserId;

    @Column(name = "review_note", length = 1000)
    private String reviewNote;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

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

package com.hnp.filemanagement.doccontrol.document.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Controlled document revision (roadmap 8.19).
 *
 * <p>Lifecycle: {@code DRAFT → IN_REVIEW → APPROVED → EFFECTIVE → SUPERSEDED / OBSOLETE}.
 * Database partial unique index {@code uq_ims_dr_one_effective} enforces at most one
 * {@code EFFECTIVE} revision per controlled document at any instant.
 */
@Entity
@Table(name = "controlled_document_revision")
@Getter
@Setter
public class ControlledDocumentRevision extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "document_id", nullable = false)
    private Integer documentId;

    @Column(name = "revision_number", nullable = false)
    private int revisionNumber;

    @Column(name = "revision_label", nullable = false, length = 32)
    private String revisionLabel;

    @Column(name = "file_details_id")
    private Integer fileDetailsId;

    @Column(name = "signed_file_info_id")
    private Integer signedFileInfoId;

    @Column(name = "signed_file_details_id")
    private Integer signedFileDetailsId;

    @Column(name = "review_cycle", nullable = false)
    private int reviewCycle = 1;

    /** SEQUENTIAL (stage-by-stage) or PARALLEL (all stages active immediately). */
    @Column(name = "approval_mode", nullable = false, length = 20)
    private String approvalMode = "SEQUENTIAL";

    @Column(name = "returned_reason", length = 1000)
    private String returnedReason;

    @Column(name = "change_summary", length = 2000)
    private String changeSummary;

    /** DRAFT, IN_REVIEW, APPROVED, EFFECTIVE, SUPERSEDED, OBSOLETE */
    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "effective_from")
    private LocalDate effectiveFrom;

    @Column(name = "superseded_at")
    private Instant supersededAt;

    @Column(name = "approved_by_user_id")
    private Integer approvedByUserId;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "published_by_user_id")
    private Integer publishedByUserId;

    @Column(name = "published_at")
    private Instant publishedAt;

    /** The author: who made the draft, or whom it was handed over to since (the events say who, when and why). */
    @Column(name = "created_by_user_id", nullable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

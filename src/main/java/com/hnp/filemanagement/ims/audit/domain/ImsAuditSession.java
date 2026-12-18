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
import java.time.LocalDate;

/** Individual Audit Session belonging to an {@link ImsAuditProgramme} (roadmap 8.16). */
@Entity
@Table(name = "ims_audit_session")
@Getter
@Setter
public class ImsAuditSession extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "programme_id", nullable = false)
    private Integer programmeId;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    @Column(name = "audited_unit_id")
    private Integer auditedUnitId;

    @Column(name = "lead_auditor_user_id", nullable = false)
    private Integer leadAuditorUserId;

    @Column(name = "standard_edition_id")
    private Integer standardEditionId;

    /** PLANNED, IN_PROGRESS, REVIEW_PENDING, REPORT_APPROVED, COMPLETED, CANCELLED */
    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Enumerated(EnumType.STRING)
    @Column(name = "confidentiality", nullable = false, length = 32)
    private ImsConfidentiality confidentiality = ImsConfidentiality.ORDINARY;

    @Column(name = "planned_date")
    private LocalDate plannedDate;

    @Column(name = "actual_date")
    private LocalDate actualDate;

    @Column(name = "summary", length = 2000)
    private String summary;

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

package com.hnp.filemanagement.ims.audit.domain;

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

/** Annual/periodic ISO 19011 Audit Programme (roadmap 8.16). */
@Entity
@Table(name = "ims_audit_programme")
@Getter
@Setter
public class ImsAuditProgramme extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    @Column(name = "jalali_year", nullable = false)
    private int jalaliYear;

    /** INTERNAL, EXTERNAL */
    @Column(name = "audit_type", nullable = false, length = 20)
    private String auditType;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    /** The code and the title as the list's search compares them; written with either of them, never by itself. */
    @Setter(AccessLevel.NONE)
    @Column(name = "search_key", nullable = false)
    private String searchKey;

    @Column(name = "scope", length = 2000)
    private String scope;

    @Column(name = "objectives", length = 2000)
    private String objectives;

    @Column(name = "owner_unit_id")
    private Integer ownerUnitId;

    @Column(name = "coordinator_user_id", nullable = false)
    private Integer coordinatorUserId;

    /** DRAFT, SUBMITTED, APPROVED, IN_PROGRESS, COMPLETED, CANCELLED */
    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Enumerated(EnumType.STRING)
    @Column(name = "confidentiality", nullable = false, length = 32)
    private ImsConfidentiality confidentiality = ImsConfidentiality.ORDINARY;

    @Column(name = "planned_start_date")
    private LocalDate plannedStartDate;

    @Column(name = "planned_end_date")
    private LocalDate plannedEndDate;

    @Column(name = "approved_by_user_id")
    private Integer approvedByUserId;

    @Column(name = "approved_at")
    private Instant approvedAt;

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

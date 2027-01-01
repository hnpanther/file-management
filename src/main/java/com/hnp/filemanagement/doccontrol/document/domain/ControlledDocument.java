package com.hnp.filemanagement.doccontrol.document.domain;

import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlSearchKey;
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
 * ISO 9001 §7.5 Controlled Document (roadmap 8.19): system-wide unique code, owner unit,
 * DMS {@code folderId}/{@code fileInfoId}, periodic review schedule, and lifecycle status.
 */
@Entity
@Table(name = "controlled_document")
@Getter
@Setter
public class ControlledDocument extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    /** PR (Procedure), WI (Work Instruction), BL (By-Law/آیین‌نامه), FR (Form), PL (Policy), ST (Standard) */
    @Column(name = "document_type", nullable = false, length = 24)
    private String documentType;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    /** The code and the title as the list's search compares them; written with either of them, never by itself. */
    @Setter(AccessLevel.NONE)
    @Column(name = "search_key", nullable = false)
    private String searchKey;

    @Column(name = "owner_unit_id")
    private Integer ownerUnitId;

    @Column(name = "folder_id")
    private Integer folderId;

    @Column(name = "file_info_id")
    private Integer fileInfoId;

    @Column(name = "review_cycle_months", nullable = false)
    private int reviewCycleMonths = 12;

    @Column(name = "next_review_date")
    private LocalDate nextReviewDate;

    /** DRAFT, ACTIVE, OBSOLETE */
    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Enumerated(EnumType.STRING)
    @Column(name = "confidentiality", nullable = false, length = 32)
    private Confidentiality confidentiality = Confidentiality.ORDINARY;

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
        this.searchKey = DocControlSearchKey.of(code, title);
    }

    public void setTitle(String title) {
        this.title = title;
        this.searchKey = DocControlSearchKey.of(code, title);
    }
}

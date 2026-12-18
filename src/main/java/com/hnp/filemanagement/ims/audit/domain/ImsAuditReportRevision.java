package com.hnp.filemanagement.ims.audit.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/** Frozen issued Audit Report snapshot (JSONB + optional DMS .docx file, roadmap 8.16 AUD-05). */
@Entity
@Table(name = "ims_audit_report_revision")
@Getter
@Setter
public class ImsAuditReportRevision extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "session_id", nullable = false)
    private Integer sessionId;

    @Column(name = "revision_number", nullable = false)
    private int revisionNumber;

    @Column(name = "form_code", nullable = false, length = 64)
    private String formCode;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "snapshot_json", nullable = false)
    private String snapshotJson;

    @Column(name = "file_info_id")
    private Integer fileInfoId;

    @Column(name = "file_details_id")
    private Integer fileDetailsId;

    @Column(name = "reason", length = 500)
    private String reason;

    @Column(name = "issued_by_user_id", nullable = false)
    private Integer issuedByUserId;

    @Column(name = "issued_at", nullable = false)
    private Instant issuedAt;
}

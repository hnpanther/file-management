package com.hnp.filemanagement.ims.audit.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** Audit team assignment (internal user or external auditor) on an {@link ImsAuditSession}. */
@Entity
@Table(name = "ims_auditor_assignment")
@Getter
@Setter
public class ImsAuditorAssignment extends AbstractEntity {

    @Column(name = "session_id", nullable = false)
    private Integer sessionId;

    @Column(name = "user_id")
    private Integer userId;

    @Column(name = "external_auditor_name", length = 200)
    private String externalAuditorName;

    /** LEAD, MEMBER */
    @Column(name = "role", nullable = false, length = 20)
    private String role;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

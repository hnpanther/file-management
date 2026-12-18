package com.hnp.filemanagement.ims.capa.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** Idempotent source link (e.g., FINDING#id -> CAPA case) preventing duplicate cases on retry (CAPA-AC-01). */
@Entity
@Table(name = "ims_action_case_source")
@Getter
@Setter
public class ImsActionCaseSource extends AbstractEntity {

    @Column(name = "action_case_id", nullable = false)
    private Integer actionCaseId;

    @Column(name = "source_type", nullable = false, length = 32)
    private String sourceType;

    @Column(name = "source_id", nullable = false)
    private Integer sourceId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

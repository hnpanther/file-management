package com.hnp.filemanagement.ims.capa.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** Root cause analysis entry (5-Why, Fishbone, Fault Tree, etc.) authored on an {@link ImsActionCase}. */
@Entity
@Table(name = "ims_root_cause")
@Getter
@Setter
public class ImsRootCause extends AbstractEntity {

    @Column(name = "action_case_id", nullable = false)
    private Integer actionCaseId;

    @Column(name = "method", nullable = false, length = 64)
    private String method;

    @Column(name = "analysis_text", nullable = false, length = 4000)
    private String analysisText;

    @Column(name = "author_user_id", nullable = false)
    private Integer authorUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

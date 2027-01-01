package com.hnp.filemanagement.doccontrol.document.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * Configurable document type for Document Control (roadmap 8.26 step 2), defining the code prefix,
 * Persian display title, default periodic review cycle, active flag, and optional default approval route.
 */
@Entity
@Table(name = "controlled_document_type")
@Getter
@Setter
public class ControlledDocumentType extends AbstractEntity {

    @Column(name = "code_prefix", nullable = false, length = 16)
    private String codePrefix;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "review_period_months", nullable = false)
    private int reviewPeriodMonths = 12;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    /** SEQUENTIAL or PARALLEL */
    @Column(name = "default_approval_mode", nullable = false, length = 16)
    private String defaultApprovalMode = "SEQUENTIAL";

    /** Optional JSON array of default route entries: [{stageNumber, stageRule, roleLabel, approverUserId}]. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "default_route_json")
    private String defaultRouteJson;

    @Column(name = "created_by_user_id", updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_by_user_id")
    private Integer updatedByUserId;

    @Column(name = "updated_at")
    private Instant updatedAt;
}

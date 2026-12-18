package com.hnp.filemanagement.ims.document.domain;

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
 * Immutable published (or editable draft) version of an {@link ImsFormTemplate} (roadmap 8.5 #1).
 * Stores the JSON field schema and optional DMS reference to the Word ({@code .docx}) template.
 */
@Entity
@Table(name = "ims_form_template_version")
@Getter
@Setter
public class ImsFormTemplateVersion extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "template_id", nullable = false)
    private Integer templateId;

    @Column(name = "version_number", nullable = false)
    private int versionNumber;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "schema_json", nullable = false)
    private String schemaJson;

    @Column(name = "docx_file_info_id")
    private Integer docxFileInfoId;

    @Column(name = "docx_file_details_id")
    private Integer docxFileDetailsId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "placeholders_json")
    private String placeholdersJson;

    /** DRAFT, PUBLISHED, ARCHIVED */
    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "published_by_user_id")
    private Integer publishedByUserId;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

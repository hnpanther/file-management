package com.hnp.filemanagement.wordtemplate.domain;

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
 * A filled form submission pinning its exact {@link WordTemplateVersion}, storing validated JSON
 * answers and the generated Word ({@code .docx}) file revision stored in DMS.
 */
@Entity
@Table(name = "word_template_submission")
@Getter
@Setter
public class WordTemplateSubmission extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "submission_code", nullable = false, length = 64)
    private String submissionCode;

    @Column(name = "template_version_id", nullable = false)
    private Integer templateVersionId;

    @Column(name = "controlled_document_id")
    private Integer controlledDocumentId;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "data_json", nullable = false)
    private String dataJson;

    @Column(name = "generated_file_info_id")
    private Integer generatedFileInfoId;

    @Column(name = "generated_file_details_id")
    private Integer generatedFileDetailsId;

    /** DRAFT, SUBMITTED, GENERATED */
    @Column(name = "status", nullable = false, length = 24)
    private String status;

    @Column(name = "submitted_by_user_id", nullable = false)
    private Integer submittedByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}

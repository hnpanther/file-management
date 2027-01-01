package com.hnp.filemanagement.wordtemplate.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Logical definition of a reusable IMS Form + Word ({@code .docx}) Template (roadmap 8.2, 8.5).
 * Concrete schemas and {@code .docx} files live on immutable {@link WordTemplateVersion} rows.
 */
@Entity
@Table(name = "word_template")
@Getter
@Setter
public class WordTemplate extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "template_key", nullable = false, length = 64)
    private String templateKey;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "document_type", nullable = false, length = 24)
    private String documentType;

    @Column(name = "target_folder_id")
    private Integer targetFolderId;

    @Column(name = "file_name_pattern", length = 200)
    private String fileNamePattern;

    @Column(name = "allow_target_override", nullable = false)
    private boolean allowTargetOverride = true;

    /** NEW_OR_VERSION or NEW_FILE */
    @Column(name = "output_mode", nullable = false, length = 24)
    private String outputMode = "NEW_OR_VERSION";

    @Column(name = "owner_unit_id")
    private Integer ownerUnitId;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}

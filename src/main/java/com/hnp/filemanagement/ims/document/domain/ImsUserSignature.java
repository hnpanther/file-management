package com.hnp.filemanagement.ims.document.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Self-hosted PNG/JPEG signature image & optional title stored for an IMS user so approved
 * controlled Word ({@code .docx}) documents can embed real visual approval signatures via Apache POI.
 */
@Entity
@Table(name = "ims_user_signature")
@Getter
@Setter
public class ImsUserSignature extends AbstractEntity {

    @Column(name = "user_id", nullable = false, unique = true)
    private Integer userId;

    @Column(name = "display_title", length = 150)
    private String displayTitle;

    @Column(name = "content_type", nullable = false, length = 50)
    private String contentType;

    @Column(name = "image_bytes", nullable = false)
    private byte[] imageBytes;

    @Column(name = "updated_by_user_id", nullable = false)
    private Integer updatedByUserId;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}

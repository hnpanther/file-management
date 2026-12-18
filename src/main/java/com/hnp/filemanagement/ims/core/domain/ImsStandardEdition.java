package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** Versioned edition of a standard (e.g., 2015 for ISO 9001:2015) so historical findings stay pinned. */
@Entity
@Table(name = "ims_standard_edition")
@Getter
@Setter
public class ImsStandardEdition extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "standard_id", nullable = false)
    private Integer standardId;

    @Column(name = "edition_code", nullable = false, length = 64)
    private String editionCode;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

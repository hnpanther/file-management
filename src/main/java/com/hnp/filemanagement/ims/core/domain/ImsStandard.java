package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** Management system standard (e.g., ISO 9001, ISO 14001, ISO 45001, ISO 27001). */
@Entity
@Table(name = "ims_standard")
@Getter
@Setter
public class ImsStandard extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

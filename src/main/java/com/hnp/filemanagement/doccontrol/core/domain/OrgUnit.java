package com.hnp.filemanagement.doccontrol.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Organizational unit hierarchy (roadmap 8.15 CORE-01) with materialized {@code path} (e.g. {@code /1/4/})
 * mirroring the proven folder-tree design for O(1) prefix scope checks.
 */
@Entity
@Table(name = "org_unit")
@Getter
@Setter
public class OrgUnit extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Column(name = "parent_id")
    private Integer parentId;

    @Column(name = "path", nullable = false, length = 500)
    private String path;

    @Column(name = "depth", nullable = false)
    private int depth;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "supervisor_user_id")
    private Integer supervisorUserId;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;
}

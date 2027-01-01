package com.hnp.filemanagement.doccontrol.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Unit-scoped IMS access grant attached to a shared {@code role} (roadmap 8.14).
 * {@code verb} is {@code READ} or {@code WRITE}.
 */
@Entity
@Table(name = "doc_control_role_unit_grant")
@Getter
@Setter
public class DocControlRoleUnitGrant extends AbstractEntity {

    @Column(name = "role_id", nullable = false)
    private Integer roleId;

    @Column(name = "org_unit_id", nullable = false)
    private Integer orgUnitId;

    @Column(name = "include_below", nullable = false)
    private boolean includeBelow = true;

    @Column(name = "verb", nullable = false, length = 16)
    private String verb;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

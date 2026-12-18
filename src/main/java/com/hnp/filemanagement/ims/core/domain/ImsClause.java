package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/** Standard clause belonging strictly to an {@link ImsStandardEdition} (composite FK enforced in DB). */
@Entity
@Table(name = "ims_clause")
@Getter
@Setter
public class ImsClause extends AbstractEntity {

    @Column(name = "edition_id", nullable = false)
    private Integer editionId;

    @Column(name = "parent_id")
    private Integer parentId;

    @Column(name = "code", nullable = false, length = 64)
    private String code;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "active", nullable = false)
    private boolean active = true;
}

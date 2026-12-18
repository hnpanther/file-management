package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** Configurable basic data catalog with stable keys and Persian/English labels (roadmap 8.15 CORE-04/05). */
@Entity
@Table(name = "ims_lookup")
@Getter
@Setter
public class ImsLookup extends AbstractEntity {

    @Column(name = "category", nullable = false, length = 64)
    private String category;

    @Column(name = "stable_key", nullable = false, length = 64)
    private String stableKey;

    @Column(name = "label_fa", nullable = false, length = 200)
    private String labelFa;

    @Column(name = "label_en", length = 200)
    private String labelEn;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "active", nullable = false)
    private boolean active = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

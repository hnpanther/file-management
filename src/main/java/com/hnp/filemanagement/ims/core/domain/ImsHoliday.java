package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;

/** Non-working holiday for working-day deadline calculations (roadmap 8.15 CORE-07). */
@Entity
@Table(name = "ims_holiday")
@Getter
@Setter
public class ImsHoliday extends AbstractEntity {

    @Column(name = "holiday_date", nullable = false, unique = true)
    private LocalDate holidayDate;

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private Integer createdByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

package com.hnp.filemanagement.report.access.domain;

import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Periodic access review sign-off record (roadmap 13.7, ISO 27001 A.5.18).
 *
 * <p>Records that an authorized reviewer inspected the overall access report, a role, an API key,
 * a folder, or a user at a specific point in time, with an optional note.
 */
@Entity
@Table(name = "access_review")
@Getter
@Setter
public class AccessReview extends AbstractEntity {

    @Enumerated(EnumType.STRING)
    @Column(name = "subject_kind", nullable = false, length = 20)
    private AccessReviewSubjectKind subjectKind;

    @Column(name = "subject_id")
    private Integer subjectId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "reviewed_by", nullable = false)
    private User reviewedBy;

    @Column(name = "reviewed_at", nullable = false)
    private Instant reviewedAt;

    @Column(name = "note", length = 1000)
    private String note;
}

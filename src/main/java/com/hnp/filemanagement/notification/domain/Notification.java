package com.hnp.filemanagement.notification.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * In-app notification row (roadmap 13.3 + 8.15). Never stores confidential document body content —
 * only the record title, status/deadline summary, and an application link.
 */
@Entity
@Table(name = "notification")
@Getter
@Setter
public class Notification extends AbstractEntity {

    @Column(name = "external_id", nullable = false, length = 36, unique = true)
    private String externalId;

    @Column(name = "recipient_user_id", nullable = false)
    private Integer recipientUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 50)
    private NotificationKind kind;

    @Column(name = "title", nullable = false, length = 250)
    private String title;

    @Column(name = "body", length = 1000)
    private String body;

    @Column(name = "subject_type", length = 50)
    private String subjectType;

    @Column(name = "subject_id")
    private Integer subjectId;

    @Column(name = "link_url", length = 500)
    private String linkUrl;

    @Column(name = "dedupe_key", length = 200)
    private String dedupeKey;

    @Column(name = "is_read", nullable = false)
    private boolean read;

    @Column(name = "read_at")
    private Instant readAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}

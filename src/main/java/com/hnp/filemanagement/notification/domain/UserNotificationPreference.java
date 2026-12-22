package com.hnp.filemanagement.notification.domain;

import com.hnp.filemanagement.shared.domain.AbstractEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Per-user notification delivery preferences, including an optional personal webhook endpoint
 * invoked asynchronously whenever a new notification is created for the user.
 */
@Entity
@Table(name = "user_notification_preference")
@Getter
@Setter
public class UserNotificationPreference extends AbstractEntity {

    @Column(name = "user_id", nullable = false, unique = true)
    private Integer userId;

    @Column(name = "webhook_enabled", nullable = false)
    private boolean webhookEnabled;

    @Column(name = "webhook_url", length = 500)
    private String webhookUrl;

    @Column(name = "webhook_secret", length = 2000)
    private String webhookSecret;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}

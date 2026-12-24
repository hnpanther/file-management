package com.hnp.filemanagement.notification.persistence;

import com.hnp.filemanagement.notification.domain.UserNotificationPreference;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface UserNotificationPreferenceRepository extends JpaRepository<UserNotificationPreference, Integer> {

    Optional<UserNotificationPreference> findByUserId(int userId);

    /** Everybody whose own notification webhook is switched on. */
    @Query("SELECT p.userId FROM UserNotificationPreference p WHERE p.webhookEnabled = true AND p.webhookUrl IS NOT NULL")
    List<Integer> findUserIdsWithWebhook();
}

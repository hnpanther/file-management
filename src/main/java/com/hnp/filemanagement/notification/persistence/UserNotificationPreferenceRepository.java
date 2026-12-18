package com.hnp.filemanagement.notification.persistence;

import com.hnp.filemanagement.notification.domain.UserNotificationPreference;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserNotificationPreferenceRepository extends JpaRepository<UserNotificationPreference, Integer> {

    Optional<UserNotificationPreference> findByUserId(int userId);
}

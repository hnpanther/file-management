package com.hnp.filemanagement.notification.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.notification.domain.NotificationService;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

/**
 * Navigation helper exposing the signed-in user's unread notification count to {@code navbar.html}.
 */
@Component("notificationNav")
public class NotificationNavHelper {

    private final NotificationService notificationService;

    public NotificationNavHelper(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    public long unreadCount(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UserDetailsImpl principal)) {
            return 0;
        }
        return notificationService.unreadCount(principal.getId());
    }
}

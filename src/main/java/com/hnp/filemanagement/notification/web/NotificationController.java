package com.hnp.filemanagement.notification.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Self-service personal notification inbox (roadmap 13.3).
 *
 * <p>Strictly scoped to the authenticated user's own notifications ({@code isAuthenticated()}).
 */
@Controller
@RequestMapping("/notifications")
@PreAuthorize("isAuthenticated()")
public class NotificationController {

    private final NotificationService notificationService;
    private final GlobalGeneralLogging globalGeneralLogging;

    public NotificationController(NotificationService notificationService,
                                  GlobalGeneralLogging globalGeneralLogging) {
        this.notificationService = notificationService;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    @GetMapping
    public String inbox(@AuthenticationPrincipal UserDetailsImpl principal,
                        @RequestParam(name = "unread", defaultValue = "false") boolean unreadOnly,
                        Model model) {
        model.addAttribute("notifications", notificationService.listForUser(principal.getId(), unreadOnly, 100));
        model.addAttribute("unreadOnly", unreadOnly);
        model.addAttribute("unreadCount", notificationService.unreadCount(principal.getId()));
        return "notifications/inbox.html";
    }

    @PostMapping("/{externalId}/read")
    public String markRead(@AuthenticationPrincipal UserDetailsImpl principal,
                           @PathVariable("externalId") String externalId,
                           @RequestParam(name = "redirect", required = false) String redirect) {
        globalGeneralLogging.detail("mark notification read externalId=" + externalId);
        notificationService.markRead(externalId, principal.getId());
        if (redirect != null && redirect.startsWith("/") && !redirect.startsWith("//")) {
            return "redirect:" + redirect;
        }
        return "redirect:/notifications";
    }

    @PostMapping("/read-all")
    public String markAllRead(@AuthenticationPrincipal UserDetailsImpl principal) {
        int count = notificationService.markAllRead(principal.getId());
        globalGeneralLogging.detail("mark all notifications read count=" + count);
        return "redirect:/notifications";
    }
}

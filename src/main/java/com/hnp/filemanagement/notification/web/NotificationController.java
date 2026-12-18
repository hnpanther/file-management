package com.hnp.filemanagement.notification.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Self-service personal notification inbox and personal webhook preference controller (roadmap 13.3).
 *
 * <p>Strictly scoped to the authenticated user's own notifications ({@code isAuthenticated()}).
 */
@Controller
@RequestMapping("/notifications")
@PreAuthorize("isAuthenticated()")
public class NotificationController {

    private final NotificationService notificationService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public NotificationController(NotificationService notificationService,
                                  GlobalGeneralLogging globalGeneralLogging,
                                  UiMessages messages) {
        this.notificationService = notificationService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @GetMapping
    public String inbox(@AuthenticationPrincipal UserDetailsImpl principal,
                        @RequestParam(name = "unread", defaultValue = "false") boolean unreadOnly,
                        Model model) {
        model.addAttribute("notifications", notificationService.listForUser(principal.getId(), unreadOnly, 100));
        model.addAttribute("unreadOnly", unreadOnly);
        model.addAttribute("unreadCount", notificationService.unreadCount(principal.getId()));
        model.addAttribute("preference", notificationService.getPreference(principal.getId()));
        return "notifications/inbox.html";
    }

    @PostMapping("/preferences")
    public String savePreferences(@AuthenticationPrincipal UserDetailsImpl principal,
                                  @RequestParam(name = "webhookEnabled", defaultValue = "false") boolean webhookEnabled,
                                  @RequestParam(name = "webhookUrl", required = false) String webhookUrl,
                                  @RequestParam(name = "webhookSecret", required = false) String webhookSecret,
                                  RedirectAttributes flash) {
        globalGeneralLogging.detail("update user notification webhook preference enabled=" + webhookEnabled);
        try {
            notificationService.savePreference(principal.getId(), webhookEnabled, webhookUrl, webhookSecret);
            flash.addFlashAttribute("notifSuccess", messages.get("notifications.webhook.saved"));
        } catch (InvalidDataException e) {
            flash.addFlashAttribute("notifError",
                    e.getMessageCode().isPresent()
                            ? messages.get(e.getMessageCode().get(), e.getMessageArguments())
                            : e.getMessage());
        }
        return "redirect:/notifications";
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

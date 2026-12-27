package com.hnp.filemanagement.identity.web;

import com.hnp.filemanagement.identity.security.ActiveUserSessions;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpServletRequest;
import com.hnp.filemanagement.identity.domain.PasswordPolicyService;
import com.hnp.filemanagement.identity.domain.UserService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Self-service password change for any signed-in local user (roadmap 13.14).
 *
 * <p>Deliberately requires only authentication (no {@code CHANGE_USER_PASSWORD} admin permission)
 * because every local user must be able to rotate their own password — especially when an
 * administrator has flagged {@code must_change_password} on their account.
 */
@Controller
@RequestMapping("/account/change-password")
@PreAuthorize("isAuthenticated()")
public class AccountPasswordController {

    private static final String VIEW = "user/account-change-password.html";

    private final UserService userService;
    private final PasswordPolicyService passwordPolicyService;
    private final ActiveUserSessions activeUserSessions;
    private final UiMessages messages;
    private final GlobalGeneralLogging globalGeneralLogging;

    public AccountPasswordController(UserService userService,
                                     PasswordPolicyService passwordPolicyService,
                                     ActiveUserSessions activeUserSessions,
                                     UiMessages messages,
                                     GlobalGeneralLogging globalGeneralLogging) {
        this.userService = userService;
        this.passwordPolicyService = passwordPolicyService;
        this.activeUserSessions = activeUserSessions;
        this.messages = messages;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    @GetMapping
    public String page(@AuthenticationPrincipal UserDetailsImpl userDetails,
                       @RequestParam(value = "forced", required = false) String forced,
                       Model model) {
        globalGeneralLogging.detail("self-service change password page");
        populate(model, userDetails, forced != null || userDetails.isMustChangePassword(), false, false, "");
        return VIEW;
    }

    @PostMapping
    public String submit(@AuthenticationPrincipal UserDetailsImpl userDetails,
                         @RequestParam(value = "currentPassword", required = false) String currentPassword,
                         @RequestParam(value = "newPassword", required = false) String newPassword,
                         @RequestParam(value = "passwordConfirmation", required = false) String passwordConfirmation,
                         HttpServletRequest request,
                         Model model) {
        int principalId = userDetails.getId();
        boolean wasForced = userDetails.isMustChangePassword();
        globalGeneralLogging.detail("self-service change password");

        if (currentPassword == null || currentPassword.isEmpty() || newPassword == null || newPassword.isEmpty()) {
            populate(model, userDetails, wasForced, true, false, messages.get("form.invalid"));
            return VIEW;
        }
        if (!newPassword.equals(passwordConfirmation)) {
            populate(model, userDetails, wasForced, true, false, messages.get("user.password.mismatch"));
            return VIEW;
        }

        try {
            userService.changeOwnPassword(principalId, currentPassword, newPassword);
            // Whoever knew the old password may be signed in with it: every other session of the account ends (issue 161).
            HttpSession session = request.getSession(false);
            activeUserSessions.endSessionsOfExcept(principalId, session == null ? null : session.getId());
            // Clear the flag on the live session principal so the user can proceed immediately.
            userDetails.setMustChangePassword(false);
            if (wasForced) {
                return "redirect:/";
            }
            populate(model, userDetails, false, true, true, messages.get("user.password.ownChanged"));
            return VIEW;
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            String message = e.getMessageCode()
                    .map(code -> messages.get(code, e.getMessageArguments()))
                    .orElseGet(() -> messages.get("form.invalid"));
            populate(model, userDetails, wasForced, true, false, message);
            return VIEW;
        }
    }

    private void populate(Model model, UserDetailsImpl userDetails, boolean forced,
                          boolean showMessage, boolean valid, String message) {
        model.addAttribute("username", userDetails.getUsername());
        model.addAttribute("adOnly", userDetails.getLoginType() == PasswordPolicyService.LOGIN_TYPE_AD_ONLY);
        model.addAttribute("forced", forced);
        model.addAttribute("policy", passwordPolicyService.policy());
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);
    }
}

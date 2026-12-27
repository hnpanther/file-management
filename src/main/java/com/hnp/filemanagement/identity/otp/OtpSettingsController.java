package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.identity.otp.OtpSettingService.Form;
import com.hnp.filemanagement.identity.otp.OtpSettingService.View;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.identity.domain.UserDTO;
import com.hnp.filemanagement.identity.domain.UserService;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The one-time code at sign-in, set (roadmap 13.23): the sending service, the text, a test, the switch - and whether one
 * person is asked for a code, from that person's page. <b>With {@code ADMIN} alone</b>, as roles and API keys are: whoever
 * may say where the codes are sent, or who is asked for one, is past them.
 */
@Controller
public class OtpSettingsController {

    private static final String PAGE = "/settings/otp";
    private static final String VIEW = "settings/otp.html";

    private final OtpSettingService settings;
    private final UserOtpService userOtpService;
    private final UserService userService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public OtpSettingsController(OtpSettingService settings, UserOtpService userOtpService, UserService userService,
                                 GlobalGeneralLogging globalGeneralLogging, UiMessages messages) {
        this.settings = settings;
        this.userOtpService = userOtpService;
        this.userService = userService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @GetMapping(PAGE)
    public String page(@AuthenticationPrincipal UserDetailsImpl userDetails, Model model) {
        globalGeneralLogging.detail("one-time code settings page");
        UserDTO me = userService.getUserDtoById(userDetails.getId());
        View view = settings.view();
        fill(model, view, new Form(view.url(), view.headerName(), null,
                view.message() == null ? messages.get("otp.settings.defaultMessage") : view.message(),
                me.getPhoneNumber(), me.getEmail()));
        return VIEW;
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(PAGE)
    public String save(@AuthenticationPrincipal UserDetailsImpl userDetails,
                       @RequestParam(value = "url", required = false) String url,
                       @RequestParam(value = "headerName", required = false) String headerName,
                       @RequestParam(value = "headerValue", required = false) String headerValue,
                       @RequestParam(value = "message", required = false) String message,
                       @RequestParam(value = "testPhone", required = false) String testPhone,
                       @RequestParam(value = "testEmail", required = false) String testEmail,
                       Model model, RedirectAttributes redirect) {
        globalGeneralLogging.detail("save one-time code settings");
        Form form = new Form(url, headerName, headerValue, message, testPhone, testEmail);
        try {
            settings.save(form, userDetails.getId());
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            // What was typed stays, but for the header's value, which is never sent to a page.
            model.addAttribute("refused", reasonOf(e));
            fill(model, settings.view(), form);
            return VIEW;
        }
        redirect.addFlashAttribute("saved", messages.get("otp.settings.saved"));
        return "redirect:" + PAGE;
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(PAGE + "/test")
    public String test(@AuthenticationPrincipal UserDetailsImpl userDetails,
                       @RequestParam(value = "testPhone", required = false) String phone,
                       @RequestParam(value = "testEmail", required = false) String email, RedirectAttributes redirect) {
        globalGeneralLogging.detail("send a test one-time code");
        return after(redirect, "otp.settings.tested", () -> settings.test(phone, email, userDetails.getId()));
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(PAGE + "/enabled")
    public String setEnabled(@AuthenticationPrincipal UserDetailsImpl userDetails, @RequestParam("enabled") boolean enabled,
                             RedirectAttributes redirect) {
        globalGeneralLogging.detail("one-time codes at sign-in enabled=" + enabled);
        return after(redirect, enabled ? "otp.settings.switchedOn" : "otp.settings.switchedOff",
                () -> settings.setEnabled(enabled, userDetails.getId()));
    }

    /** One person's own switch, from their page. */
    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping("/users/{userId}/otp")
    public String setEnabledForUser(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("userId") int userId,
                                    @RequestParam("enabled") boolean enabled, RedirectAttributes redirect) {
        globalGeneralLogging.detail("one-time code of user id=" + userId + " enabled=" + enabled);
        try {
            userOtpService.setEnabled(userId, enabled, userDetails.getId());
            redirect.addFlashAttribute("otpMessage", messages.get(enabled ? "user.otp.switchedOn" : "user.otp.switchedOff"));
            redirect.addFlashAttribute("otpValid", true);
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            redirect.addFlashAttribute("otpMessage", reasonOf(e));
            redirect.addFlashAttribute("otpValid", false);
        }
        return "redirect:/users/" + userId;
    }

    private String after(RedirectAttributes redirect, String done, Runnable change) {
        try {
            change.run();
            redirect.addFlashAttribute("saved", messages.get(done));
        } catch (InvalidDataException e) {
            globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
            redirect.addFlashAttribute("refused", reasonOf(e));
        }
        return "redirect:" + PAGE;
    }

    private String reasonOf(InvalidDataException e) {
        return e.getMessageCode().map(code -> messages.get(code, e.getMessageArguments()))
                .orElseGet(() -> messages.get("form.invalid"));
    }

    private static void fill(Model model, View view, Form form) {
        model.addAttribute("otp", view);
        model.addAttribute("form", form);
    }
}

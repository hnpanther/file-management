package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The page that asks for the code, open to whoever is between the two steps and sending anybody else to the first. The
 * code itself is posted to the security chain ({@link OneTimeCodeConfigurer}), as the password is.
 */
@Controller
public class OneTimeCodeController {

    private final OtpSignIn otpSignIn;
    private final GlobalGeneralLogging globalGeneralLogging;

    public OneTimeCodeController(OtpSignIn otpSignIn, GlobalGeneralLogging globalGeneralLogging) {
        this.otpSignIn = otpSignIn;
        this.globalGeneralLogging = globalGeneralLogging;
    }

    @GetMapping(OneTimeCodeConfigurer.PAGE)
    public String page(@AuthenticationPrincipal UserDetailsImpl userDetails, HttpServletRequest request, Model model) {
        if (userDetails != null) {
            return "redirect:/";
        }
        globalGeneralLogging.detail("one-time code page");
        return otpSignIn.destination(request).map(destination -> {
            model.addAttribute("destination", destination);
            return "security/login-code.html";
        }).orElse("redirect:/login");
    }

    @PostMapping(OneTimeCodeConfigurer.PAGE + "/resend")
    public String resend(HttpServletRequest request) {
        OtpSignIn.Sent sent = otpSignIn.again(request);
        globalGeneralLogging.detail("one-time code asked for again: " + sent);
        return "redirect:" + switch (sent) {
            case SENT -> OneTimeCodeConfigurer.PAGE + "?resent";
            case ALREADY_SENT -> OneTimeCodeConfigurer.PAGE + "?already";
            case NOT_SENT -> OneTimeCodeConfigurer.PAGE + "?notSent";
            case TOO_MANY -> OneTimeCodeConfigurer.PAGE + "?tooMany";
            case START_AGAIN -> "/login?codeAgain";
        };
    }
}

package com.hnp.filemanagement.monitoring.check;

import com.hnp.filemanagement.identity.otp.OtpHealth;
import com.hnp.filemanagement.identity.otp.OtpSettingService;
import com.hnp.filemanagement.monitoring.CheckResult;
import com.hnp.filemanagement.monitoring.CheckResult.Reading;
import com.hnp.filemanagement.monitoring.CheckResult.State;
import com.hnp.filemanagement.monitoring.Problem;
import com.hnp.filemanagement.monitoring.Severity;
import com.hnp.filemanagement.monitoring.SystemCheck;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Whether the one-time codes go out (roadmap 13.23): while they do not, whoever is asked for one cannot sign in. Read off
 * what the last sign-ins came to - no message is sent to find out - so a service that broke is noticed at the first few
 * people it kept out. And whether the operators' emergency switch was left on.
 */
@Component
public class OtpCheck implements SystemCheck {

    /** One failure is a hiccup; this many in a row are not. */
    static final int FAILURES = 3;

    private final OtpSettingService settings;
    private final OtpHealth health;
    private final UiMessages messages;

    public OtpCheck(OtpSettingService settings, OtpHealth health, UiMessages messages) {
        this.settings = settings;
        this.health = health;
        this.messages = messages;
    }

    @Override
    public String key() {
        return "otp";
    }

    @Override
    public CheckResult look(Instant now) {
        OtpSettingService.View view = settings.view();
        if (!view.enabled()) {
            return CheckResult.off(messages.get("monitoring.otp.off"));
        }
        if (view.suspended()) {
            return wrong(new Problem("suspended", Severity.WARNING, messages.get("monitoring.otp.suspended")));
        }
        if (health.failuresInARow() >= FAILURES) {
            return wrong(new Problem("sending", Severity.CRITICAL, messages.get("monitoring.otp.notSent")));
        }
        return new CheckResult(List.of(new Reading(State.OK, messages.get("monitoring.otp.on", view.people()))), List.of(), List.of());
    }

    private static CheckResult wrong(Problem problem) {
        return new CheckResult(List.of(CheckResult.readingOf(problem)), List.of(problem), List.of());
    }
}

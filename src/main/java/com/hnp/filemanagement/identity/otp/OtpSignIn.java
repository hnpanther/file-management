package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.shared.util.Digits;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.domain.UserService;
import com.hnp.filemanagement.identity.otp.OneTimeCodeException.Why;
import com.hnp.filemanagement.identity.otp.OtpChallenges.Answer;
import com.hnp.filemanagement.identity.otp.OtpChallenges.Issue;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.LoginAttempts;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.identity.signin.SignInAudit;
import com.hnp.filemanagement.identity.signin.SignInEvent.Reason;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;

import java.io.Serializable;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * The second step of signing in on the form (roadmap 13.23): the password was right, a code goes to the person, and only
 * the code signs them in. Between the two the session holds who the password was for and nothing else - no
 * authentication, no authority: to every page it is a visitor's.
 *
 * <p>Wrong codes count with wrong passwords ({@link LoginAttempts}), and a right password clears no count while a code
 * is still to come - or whoever knows the password would guess at codes for ever, signing in anew for each few.
 *
 * <p>A code that cannot be sent is a sign-in refused: letting the person in without one would make the code as good as
 * the reach of whoever can stop the service.
 */
@Component
public class OtpSignIn {

    static final String PENDING = OtpSignIn.class.getName() + ".PENDING";

    /** How long after the password a code may still be typed or asked for again. */
    static final Duration PATIENCE = Duration.ofMinutes(10);

    /** Who the password was for, and what it was checked against - a password changed meanwhile starts again. */
    private record Pending(int userId, String username, String passwordHash, int loginType, Instant until)
            implements Serializable {

        @Override
        public String toString() {
            return "Pending[user id=" + userId + "]";
        }
    }

    /** Where the code went, as the page shows it; either null when the person has none. */
    public record Destination(String phone, String email, long resendAfterSeconds) {
    }

    /** What became of sending a code. */
    public enum Sent { SENT, ALREADY_SENT, NOT_SENT, TOO_MANY, START_AGAIN }

    private final OtpSettingService settings;
    private final OtpChallenges challenges;
    private final UserRepository userRepository;
    private final UserService userService;
    private final LoginAttempts attempts;
    private final SignInAudit signInAudit;
    private final Clock clock;

    public OtpSignIn(OtpSettingService settings, OtpChallenges challenges, UserRepository userRepository,
                     UserService userService, LoginAttempts attempts, SignInAudit signInAudit, Clock clock) {
        this.settings = settings;
        this.challenges = challenges;
        this.userRepository = userRepository;
        this.userService = userService;
        this.attempts = attempts;
        this.signInAudit = signInAudit;
        this.clock = clock;
    }

    /** After a right password: sends the code and remembers, in a session of a new id, whom it is asked of. */
    public Sent begin(HttpServletRequest request, OneTimeCodeRequiredException required) {
        UserDetailsImpl user = required.user();
        Sent sent = send(request, user.getId(), user.getUsername());
        HttpSession session = request.getSession();
        if (sent != Sent.SENT && sent != Sent.ALREADY_SENT) {
            session.removeAttribute(PENDING);
            return sent;
        }
        request.changeSessionId();
        session.setAttribute(PENDING, new Pending(user.getId(), user.getUsername(), user.getPassword(), user.getLoginType(),
                Instant.now(clock).plus(PATIENCE)));
        return sent;
    }

    /** Another code, asked for on the page. */
    public Sent again(HttpServletRequest request) {
        Pending pending = pendingOf(request).orElse(null);
        if (pending == null || !settings.active() || attempts.isLocked(pending.username())) {
            return Sent.START_AGAIN;
        }
        return send(request, pending.userId(), pending.username());
    }

    /** Whom the page is for, or empty: nobody here is half signed in. */
    public Optional<Destination> destination(HttpServletRequest request) {
        return pendingOf(request).flatMap(pending -> userRepository.findById(pending.userId())
                .map(user -> new Destination(
                        user.getPhoneNumber() == null ? null : UserContacts.maskedPhone(user.getPhoneNumber()),
                        user.getEmail() == null ? null : UserContacts.maskedEmail(user.getEmail()),
                        challenges.nextAllowed(pending.userId())
                                .map(at -> Math.max(1, Duration.between(Instant.now(clock), at).toSeconds())).orElse(0L))));
    }

    /**
     * The code typed. The account is read again, as it is now: one disabled, or whose password changed since, does not
     * sign in by what was true a few minutes ago.
     *
     * @return the person, signed in
     */
    Authentication complete(HttpServletRequest request, String typed) {
        Pending pending = pendingOf(request).orElseThrow(() -> new OneTimeCodeException(Why.START_AGAIN));
        UserDetailsImpl user = asItIsNow(pending);
        if (attempts.isLocked(user.getUsername())) {
            forget(request);
            LockedException locked = new LockedException("too many failed sign-ins; try again later");
            attempts.refused(user.getUsername(), request.getRemoteAddr());
            signInAudit.refused(user.getUsername(), locked, false);
            throw locked;
        }
        Answer answer = challenges.answer(user.getId(), Digits.toAscii(typed).replaceAll("[\\s-]", ""));
        if (answer == Answer.GONE) {
            throw new OneTimeCodeException(Why.GONE);
        }
        if (answer == Answer.WRONG) {
            boolean lockedNow = attempts.failed(user.getUsername(), request.getRemoteAddr());
            signInAudit.codeRefused(request, user.getUsername(), lockedNow ? Reason.LOCKED_NOW : Reason.WRONG_CODE);
            if (lockedNow) {
                forget(request);
                throw new LockedException("too many failed sign-ins; try again later");
            }
            throw new OneTimeCodeException(Why.WRONG);
        }
        attempts.succeeded(user.getUsername());
        forget(request);
        UsernamePasswordAuthenticationToken signedIn =
                UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities());
        signedIn.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        return signedIn;
    }

    private UserDetailsImpl asItIsNow(Pending pending) {
        UserDetailsImpl user;
        try {
            user = userService.createUserDetailsFromUser(pending.username());
        } catch (ResourceNotFoundException renamed) {
            throw new OneTimeCodeException(Why.START_AGAIN);
        }
        if (!user.isEnabled()) {
            DisabledException disabled = new DisabledException("the account is disabled");
            signInAudit.refused(user.getUsername(), disabled, false);
            throw disabled;
        }
        // Codes switched off meanwhile, for everybody or for this person: the password alone is enough, from the start.
        if (user.getId() != pending.userId() || user.getLoginType() != pending.loginType()
                || !Objects.equals(user.getPassword(), pending.passwordHash()) || !settings.asks(user)) {
            throw new OneTimeCodeException(Why.START_AGAIN);
        }
        return user;
    }

    private Sent send(HttpServletRequest request, int userId, String username) {
        OtpChallenges.Issued issued = challenges.issue(userId);
        if (issued.issue() == Issue.ALREADY_SENT) {
            return Sent.ALREADY_SENT;
        }
        if (issued.issue() == Issue.TOO_MANY) {
            signInAudit.codeRefused(request, username, Reason.TOO_MANY_CODES);
            return Sent.TOO_MANY;
        }
        User person = userRepository.findById(userId).orElse(null);
        if (person == null || !settings.sendCode(person, issued.code()).sent()) {
            challenges.withdraw(userId, issued.code());
            signInAudit.codeRefused(request, username, Reason.CODE_NOT_SENT);
            return Sent.NOT_SENT;
        }
        signInAudit.codeSent(request, username);
        return Sent.SENT;
    }

    private Optional<Pending> pendingOf(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session != null && session.getAttribute(PENDING) instanceof Pending pending
                && pending.until().isAfter(Instant.now(clock)) ? Optional.of(pending) : Optional.empty();
    }

    private static void forget(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.removeAttribute(PENDING);
        }
    }
}

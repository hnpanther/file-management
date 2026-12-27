package com.hnp.filemanagement.identity.security;

import java.util.function.Predicate;
import com.hnp.filemanagement.identity.domain.UserService;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The network drive's {@link AuthenticationManager}: a name and password checked a moment ago are
 * not checked again on every request. A drive has no session and Windows sends dozens of requests to
 * open one folder; each was a BCrypt - most of its cost - or a bind to Active Directory.
 *
 * <p>What is kept is short-lived and is not the password: a keyed digest of the pair, under a key
 * made at the start and never written anywhere. What is <b>not</b> kept is the account: its row, its
 * roles and permissions are read on every request, so an account disabled, a password changed here, a
 * login type or a permission taken away counts at once, and so does a locked name. Only a password
 * changed or an account closed <b>in the directory</b> is noticed late, by {@link #KEPT} at most.
 *
 * <p>A remembered pair does not count as a sign-in for {@link LoginAttempts}: a drive left open would
 * otherwise clear, every few seconds, the count of somebody else guessing at the same name.
 */
public class RememberedCredentials implements AuthenticationManager {

    static final Duration KEPT = Duration.ofMinutes(5);

    /** Pairs remembered before the expired ones are cleared out. Only a right password is ever kept. */
    private static final int REMEMBERED = 5_000;

    private record Checked(String username, String passwordHash, int loginType, Instant until) {}

    private final AuthenticationManager delegate;
    private final UserService userService;
    private final LoginAttempts attempts;
    private final Clock clock;
    private final Predicate<UserDetailsImpl> codeAsked;
    private final SecretKeySpec key;
    private final Map<String, Checked> checked = new ConcurrentHashMap<>();

    /** @param codeAsked whether this person is asked for a one-time code, which a drive cannot give (roadmap 13.23) */
    public RememberedCredentials(AuthenticationManager delegate, UserService userService, LoginAttempts attempts,
                                 Clock clock, Predicate<UserDetailsImpl> codeAsked) {
        this.delegate = delegate;
        this.userService = userService;
        this.attempts = attempts;
        this.clock = clock;
        this.codeAsked = codeAsked;
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        this.key = new SecretKeySpec(random, "HmacSHA256");
    }

    @Override
    public Authentication authenticate(Authentication authentication) throws AuthenticationException {
        if (!(authentication instanceof UsernamePasswordAuthenticationToken) || authentication.getCredentials() == null) {
            return delegate.authenticate(authentication);
        }
        String digest = digest(authentication.getName(), authentication.getCredentials().toString());
        Instant now = Instant.now(clock);
        Checked known = checked.get(digest);
        if (known != null) {
            // A locked name goes to the delegate, which refuses it and records the refusal.
            UserDetailsImpl current = known.until().isAfter(now) && !attempts.isLocked(authentication.getName())
                    ? stillValid(known) : null;
            if (current != null) {
                UsernamePasswordAuthenticationToken again =
                        UsernamePasswordAuthenticationToken.authenticated(current, null, current.getAuthorities());
                again.setDetails(authentication.getDetails());
                return again;
            }
            checked.remove(digest, known);
        }
        Authentication authenticated = delegate.authenticate(authentication);
        if (authenticated.getPrincipal() instanceof UserDetailsImpl user) {
            if (checked.size() >= REMEMBERED) {
                checked.values().removeIf(entry -> !entry.until().isAfter(now));
            }
            if (checked.size() < REMEMBERED) {
                checked.put(digest, new Checked(user.getUsername(), user.getPassword(), user.getLoginType(), now.plus(KEPT)));
            }
        }
        return authenticated;
    }

    /** The account as it is now, or null when anything the check rested on has changed. */
    private UserDetailsImpl stillValid(Checked known) {
        try {
            UserDetailsImpl current = userService.createUserDetailsFromUser(known.username());
            boolean same = current.isEnabled() && current.isAccountNonLocked()
                    && Objects.equals(current.getPassword(), known.passwordHash())
                    && current.getLoginType() == known.loginType()
                    // Asked for a code since: a drive opened before that is refused like one opened after.
                    && !codeAsked.test(current);
            return same ? current : null;
        } catch (ResourceNotFoundException gone) {
            return null;
        }
    }

    private String digest(String username, String password) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update(username.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return HexFormat.of().formatHex(mac.doFinal(password.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("every Java platform has HmacSHA256", e);
        }
    }
}

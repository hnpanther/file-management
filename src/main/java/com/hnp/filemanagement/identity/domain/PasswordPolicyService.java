package com.hnp.filemanagement.identity.domain;

import com.hnp.filemanagement.identity.persistence.UserPasswordHistoryRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Enforces the password policy on local accounts (roadmap 13.14) and maintains password history.
 *
 * <p>Active Directory-only accounts ({@code loginType == 2}) are exempt: their password lives in the
 * directory, not here.
 */
@Service
@Transactional(readOnly = true)
public class PasswordPolicyService {

    /** Login type constant: Active Directory only. */
    public static final int LOGIN_TYPE_AD_ONLY = 2;

    private final PasswordPolicyProperties properties;
    private final UserPasswordHistoryRepository historyRepository;
    private final BCryptPasswordEncoder passwordEncoder;
    private final Clock clock;

    public PasswordPolicyService(PasswordPolicyProperties properties,
                                 UserPasswordHistoryRepository historyRepository,
                                 BCryptPasswordEncoder passwordEncoder,
                                 Clock clock) {
        this.properties = properties;
        this.historyRepository = historyRepository;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    /** Current policy configuration, for forms to display rules to users. */
    public PasswordPolicyProperties policy() {
        return properties;
    }

    /**
     * Validates a password for a newly created local account.
     *
     * @throws InvalidDataException with a localized message code if any rule fails
     */
    public void validateForCreate(String username, String rawPassword, int loginType) {
        if (!properties.enabled() || loginType == LOGIN_TYPE_AD_ONLY) {
            return;
        }
        checkRules(username, rawPassword);
    }

    /**
     * Validates a new password for an existing local account, including password reuse history.
     *
     * @throws InvalidDataException with a localized message code if any rule fails
     */
    public void validateForChange(User user, String rawPassword) {
        if (!properties.enabled() || user.getLoginType() == LOGIN_TYPE_AD_ONLY) {
            return;
        }
        checkRules(user.getUsername(), rawPassword);
        checkReuse(user, rawPassword);
    }

    /**
     * Records a newly encoded password hash into the account's history, updates {@code passwordChangedAt},
     * and prunes entries beyond the configured history depth.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPassword(User user, String encodedHash) {
        Instant now = Instant.now(clock);
        user.setPasswordChangedAt(now);

        int keep = properties.historySize();
        if (keep <= 0) {
            return;
        }

        UserPasswordHistory entry = new UserPasswordHistory();
        entry.setUser(user);
        entry.setPasswordHash(encodedHash);
        entry.setCreatedAt(now);
        historyRepository.save(entry);

        List<UserPasswordHistory> all = historyRepository.findByUserIdOrderByCreatedAtDescIdDesc(user.getId());
        if (all.size() > keep) {
            historyRepository.deleteAll(all.subList(keep, all.size()));
        }
    }

    private void checkRules(String username, String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank() || rawPassword.length() < properties.minLength()) {
            throw new InvalidDataException(
                    "password must be at least " + properties.minLength() + " characters",
                    "passwordPolicy.tooShort", properties.minLength());
        }
        if (properties.rejectUsername() && username != null) {
            String trimmedUsername = username.trim();
            if (trimmedUsername.length() >= 3
                    && rawPassword.toLowerCase(Locale.ROOT).contains(trimmedUsername.toLowerCase(Locale.ROOT))) {
                throw new InvalidDataException(
                        "password must not contain the username",
                        "passwordPolicy.containsUsername");
            }
        }
        if (properties.rejectCommon() && CommonPasswords.isCommon(rawPassword)) {
            throw new InvalidDataException(
                    "password is too common or trivial",
                    "passwordPolicy.tooCommon");
        }
    }

    private void checkReuse(User user, String rawPassword) {
        int historySize = properties.historySize();
        if (historySize <= 0) {
            return;
        }
        if (user.getPassword() != null && !user.getPassword().isBlank()
                && passwordEncoder.matches(rawPassword, user.getPassword())) {
            throw new InvalidDataException(
                    "password cannot reuse the current or any of the last " + historySize + " passwords",
                    "passwordPolicy.reused", historySize);
        }
        List<UserPasswordHistory> recent = historyRepository.findByUserIdOrderByCreatedAtDescIdDesc(user.getId());
        int checked = 0;
        for (UserPasswordHistory entry : recent) {
            if (checked >= historySize) {
                break;
            }
            if (passwordEncoder.matches(rawPassword, entry.getPasswordHash())) {
                throw new InvalidDataException(
                        "password cannot reuse any of the last " + historySize + " passwords",
                        "passwordPolicy.reused", historySize);
            }
            checked++;
        }
    }
}

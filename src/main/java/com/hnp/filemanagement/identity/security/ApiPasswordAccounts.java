package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The accounts that may still call {@code /api/**} with their password, named by the operator - nobody unless set. The API
 * takes a key and nothing else (issue 130); an integration that signed in with a password on 2.19.0 would stop with the
 * upgrade. Named here it goes on as it did, until it has its key.
 *
 * <p>Every other name is refused before its password is compared, so naming one account opens nothing to guess for the others.
 */
@Component
public class ApiPasswordAccounts {

    private static final Logger logger = LoggerFactory.getLogger(ApiPasswordAccounts.class);

    private final Set<String> usernames;

    public ApiPasswordAccounts(@Value("${filemanagement.api.password-accounts:}") List<String> usernames) {
        this.usernames = usernames.stream().map(ApiPasswordAccounts::folded).filter(name -> !name.isEmpty()).collect(Collectors.toUnmodifiableSet());
        if (!this.usernames.isEmpty()) {
            logger.warn("{} account(s) may call /api with a password (filemanagement.api.password-accounts): give each integration"
                    + " an API key and take its account out of the setting", this.usernames.size());
        }
    }

    public boolean isEmpty() {
        return usernames.isEmpty();
    }

    public boolean holds(String username) {
        return username != null && usernames.contains(folded(username));
    }

    /** The application's own check of a password, for the accounts named here alone. */
    AuthenticationManager guard(AuthenticationManager passwords) {
        return presented -> {
            if (!holds(presented.getName())) {
                throw new BadCredentialsException("the API takes an API key");
            }
            Authentication authenticated = passwords.authenticate(presented);
            if (authenticated.getPrincipal() instanceof UserDetailsImpl account) {
                // Publishing at upload was part of uploading when these clients were written; the permission is newer (issue 152).
                if (account.holds(PermissionEnum.API_SAVE_NEW_FILE) && !account.holds(PermissionEnum.API_PUBLISH_FILE)) {
                    List<PermissionEnum> held = new ArrayList<>(account.getPermissions());
                    held.add(PermissionEnum.API_PUBLISH_FILE);
                    account.setPermissions(held);
                }
                return UsernamePasswordAuthenticationToken.authenticated(account, null, account.getAuthorities());
            }
            return authenticated;
        };
    }

    private static String folded(String username) {
        return username.strip().toLowerCase(Locale.ROOT);
    }
}

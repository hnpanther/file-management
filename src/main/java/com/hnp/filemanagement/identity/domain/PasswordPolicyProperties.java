package com.hnp.filemanagement.identity.domain;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Password policy for local accounts (roadmap 13.14). Active Directory-only accounts
 * ({@code loginType == 2}) are governed by the directory and are never checked against these rules.
 *
 * @param enabled        whether the password policy is enforced on local account creation and password changes
 * @param minLength      minimum number of characters required (1..128, default 12)
 * @param historySize    number of previous passwords remembered and blocked from reuse (0..24, default 5)
 * @param rejectUsername whether a password containing the account's username (case-insensitive) is refused
 * @param rejectCommon   whether common or trivial passwords (dictionary, repeated chars, straight sequences) are refused
 */
@ConfigurationProperties(prefix = "filemanagement.auth.password-policy")
public record PasswordPolicyProperties(
        Boolean enabled,
        Integer minLength,
        Integer historySize,
        Boolean rejectUsername,
        Boolean rejectCommon) {

    public PasswordPolicyProperties {
        enabled = enabled == null || enabled;
        minLength = minLength == null ? 12 : Math.clamp(minLength, 1, 128);
        historySize = historySize == null ? 5 : Math.clamp(historySize, 0, 24);
        rejectUsername = rejectUsername == null || rejectUsername;
        rejectCommon = rejectCommon == null || rejectCommon;
    }
}

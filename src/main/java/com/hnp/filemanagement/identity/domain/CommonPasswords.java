package com.hnp.filemanagement.identity.domain;

import java.util.Locale;
import java.util.Set;

/**
 * Offline, self-hosted check for trivial and widely compromised passwords (roadmap 13.14).
 *
 * <p>Rejects:
 * <ul>
 *   <li>entries in a bundled blocklist of common passwords (compared case-insensitively, stripped of leading/trailing whitespace);</li>
 *   <li>single-character repetitions (e.g. {@code aaaaaaaaaaaa}, {@code 000000000000});</li>
 *   <li>simple ascending or descending ASCII runs (e.g. {@code 123456789012}, {@code abcdefghijkl}) and common keyboard walks.</li>
 * </ul>
 */
public final class CommonPasswords {

    private static final Set<String> BLOCKLIST = Set.of(
            "password", "password1", "password12", "password123", "password1234", "password12345",
            "password123456", "p@ssword", "p@ssword123", "p@ssw0rd", "p@ssw0rd123", "p@ssw0rd1234",
            "passw0rd", "passw0rd123", "passw0rd1234",
            "123456", "1234567", "12345678", "123456789", "1234567890", "123456789012", "1234567890123",
            "0123456789", "012345678910", "9876543210", "987654321098",
            "qwerty", "qwerty123", "qwerty1234", "qwerty12345", "qwerty123456",
            "qwertyuiop", "qwertyuiop12", "qwertyuiop123", "qwertyuiopas", "qwertyasdfgh",
            "asdfgh", "asdfghjkl", "asdfghjkl123", "zxcvbnm12345", "qazwsxedc", "qazwsxedcrfv",
            "1q2w3e4r5t6y", "1qaz2wsx3edc", "1qaz@wsx#edc", "1qaz!qaz1qaz",
            "admin", "admin123", "admin1234", "admin12345", "admin123456", "admin@123456",
            "administrator", "administrator1", "administrator123", "root12345678",
            "welcome", "welcome123", "welcome1234", "welcome12345", "welcome@1234",
            "letmein", "letmein12345", "changeme", "changeme1234", "default12345",
            "iloveyou", "iloveyou1234", "monkey123456", "dragon123456", "football1234",
            "abc123456789", "abcd12345678", "test12345678", "user12345678",
            "filemanagement", "file-management", "file_management"
    );

    private static final String KEYBOARD_WALK_1 = "1234567890-=";
    private static final String KEYBOARD_WALK_2 = "qwertyuiop[]";
    private static final String KEYBOARD_WALK_3 = "asdfghjkl;'";
    private static final String KEYBOARD_WALK_4 = "zxcvbnm,./";
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz";
    private static final String DIGITS = "01234567890123456789";

    private CommonPasswords() {
    }

    public static boolean isCommon(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            return true;
        }
        String normalized = rawPassword.trim().toLowerCase(Locale.ROOT);
        if (BLOCKLIST.contains(normalized)) {
            return true;
        }
        if (isRepeatedCharacter(normalized)) {
            return true;
        }
        if (isSimpleSequence(normalized)) {
            return true;
        }
        return false;
    }

    private static boolean isRepeatedCharacter(String s) {
        char first = s.charAt(0);
        for (int i = 1; i < s.length(); i++) {
            if (s.charAt(i) != first) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSimpleSequence(String s) {
        if (s.length() < 6) {
            return false;
        }
        String reversed = new StringBuilder(s).reverse().toString();
        return DIGITS.contains(s) || DIGITS.contains(reversed)
                || ALPHABET.contains(s) || ALPHABET.contains(reversed)
                || KEYBOARD_WALK_1.contains(s) || KEYBOARD_WALK_1.contains(reversed)
                || KEYBOARD_WALK_2.contains(s) || KEYBOARD_WALK_2.contains(reversed)
                || KEYBOARD_WALK_3.contains(s) || KEYBOARD_WALK_3.contains(reversed)
                || KEYBOARD_WALK_4.contains(s) || KEYBOARD_WALK_4.contains(reversed);
    }
}

package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.shared.util.Digits;
import com.hnp.filemanagement.shared.exception.InvalidDataException;

import java.util.regex.Pattern;

/** A person's number and e-mail address as they are stored: both optional, blank being none. */
public final class UserContacts {

    private static final Pattern PHONE = Pattern.compile("[0-9]{11}");
    /** One {@code @}, something on both sides, no space or control character: whether it exists, only sending says. */
    private static final Pattern EMAIL = Pattern.compile("[^@\\s\\p{Cntrl}]+@[^@\\s\\p{Cntrl}]+");
    private static final int MAX_EMAIL = 150;

    private UserContacts() {
    }

    /** Eleven digits, however they were typed; null for none. */
    public static String phone(String typed) {
        String phone = Digits.toAscii(typed);
        if (phone.isEmpty()) {
            return null;
        }
        if (!PHONE.matcher(phone).matches()) {
            throw new InvalidDataException("a phone number is 11 digits", "user.phone.invalid");
        }
        return phone;
    }

    /** An address, null for none. */
    public static String email(String typed) {
        String email = typed == null ? "" : typed.strip();
        if (email.isEmpty()) {
            return null;
        }
        if (email.length() > MAX_EMAIL || !EMAIL.matcher(email).matches()) {
            throw new InvalidDataException("not an e-mail address", "user.email.invalid");
        }
        return email;
    }

    /** Enough of a number for its owner to know it by: the last four digits. */
    static String maskedPhone(String phone) {
        return phone.length() <= 4 ? "****" : "*".repeat(phone.length() - 4) + phone.substring(phone.length() - 4);
    }

    /** {@code a***@example.com}. */
    static String maskedEmail(String email) {
        int at = email.indexOf('@');
        return at < 1 ? "***" : email.substring(0, 1) + "***" + email.substring(at);
    }
}

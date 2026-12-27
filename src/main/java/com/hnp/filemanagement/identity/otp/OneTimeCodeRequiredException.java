package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import org.springframework.security.core.AuthenticationException;

/**
 * The password is right and is not enough: this person is asked for a one-time code. Thrown where any refusal is, so
 * that nobody is signed in, not for a moment, by the password alone. The sign-in form asks for the code
 * ({@link OtpSignIn#begin}); the network drive, which cannot, refuses.
 */
public class OneTimeCodeRequiredException extends AuthenticationException {

    private final transient UserDetailsImpl user;

    public OneTimeCodeRequiredException(UserDetailsImpl user) {
        super("a one-time code is required");
        this.user = user;
    }

    /** Whose password it was. */
    public UserDetailsImpl user() {
        return user;
    }
}

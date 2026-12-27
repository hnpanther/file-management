package com.hnp.filemanagement.identity.otp;

import org.springframework.security.core.AuthenticationException;

/** A code not taken. */
public class OneTimeCodeException extends AuthenticationException {

    public enum Why {
        /** Not the code sent. */
        WRONG,
        /** The code sent is good no more: its time is over, it was used, or guessed at too often. */
        GONE,
        /** There is no password behind it, or no longer: sign in from the start. */
        START_AGAIN
    }

    private final Why why;

    public OneTimeCodeException(Why why) {
        super("one-time code not taken: " + why);
        this.why = why;
    }

    public Why why() {
        return why;
    }
}

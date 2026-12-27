package com.hnp.filemanagement.identity.signin;

import java.time.Instant;

/**
 * One sign-in event, as it is queued (2.17.1) - see {@code V3.19} for what each kind means. Holds what a person
 * typed as a name and never what they typed as a password; a session by its handle, never by its id.
 *
 * @param username       as typed, or the signed-in account's name
 * @param reason         why a sign-in was refused; null otherwise
 * @param sessionHandle  {@code ActiveUserSessions.handleOf} the session's id, or null
 */
public record SignInEvent(Instant occurredAt, Kind event, Channel channel, String username, String address,
                          String userAgent, Reason reason, String sessionHandle) {

    public enum Kind {
        SIGNED_IN, SIGN_IN_FAILED, SIGNED_OUT, SESSION_ENDED, SESSION_EXPIRED,
        /** The password was right and a one-time code went out (roadmap 13.23): signed in only by a SIGNED_IN after it. */
        CODE_SENT
    }

    /** The sign-in form, a password offered to the API, which takes keys only, an API key, an S3 access key, or WebDAV. */
    public enum Channel {
        WEB, API, KEY, S3, DAV
    }

    public enum Reason {
        BAD_CREDENTIALS, LOCKED, LOCKED_NOW, DISABLED, UNAVAILABLE,
        UNKNOWN_KEY, REVOKED, EXPIRED, BAD_SIGNATURE, MALFORMED, KEY_REQUIRED,
        /** One-time codes: a wrong one, one that could not be sent, too many asked for, and a drive that cannot ask. */
        WRONG_CODE, CODE_NOT_SENT, TOO_MANY_CODES, CODE_REQUIRED, OTHER
    }
}

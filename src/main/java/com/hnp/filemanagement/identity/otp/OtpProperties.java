package com.hnp.filemanagement.identity.otp;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The one-time code at sign-in (roadmap 13.23) - what the operators decide; the service that sends it is an
 * administrator's, on {@code /settings/otp}. Nothing here can stop the application from starting: a number out of
 * range is brought into it.
 *
 * @param suspended        the way in when the sending service is down for good and no administrator can sign in: true,
 *                         nobody is asked for a code whatever the page says. For an emergency, then off again
 * @param validitySeconds  how long a code is good for (120)
 * @param resendSeconds    how soon another may be sent to the same person (60)
 * @param timeoutSeconds   how long the sending service has to answer (10)
 */
@ConfigurationProperties(prefix = "filemanagement.auth.otp")
public record OtpProperties(Boolean suspended, Integer validitySeconds, Integer resendSeconds, Integer timeoutSeconds) {

    public OtpProperties {
        suspended = suspended != null && suspended;
        validitySeconds = validitySeconds == null ? 120 : Math.clamp(validitySeconds, 30, 900);
        resendSeconds = resendSeconds == null ? 60 : Math.clamp(resendSeconds, 10, 900);
        // Another is never refused while the one sent is dead already.
        resendSeconds = Math.min(resendSeconds, validitySeconds);
        timeoutSeconds = timeoutSeconds == null ? 10 : Math.clamp(timeoutSeconds, 1, 60);
    }
}

package com.hnp.filemanagement.shared.web.csp;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The {@code Content-Security-Policy} of the pages (roadmap 13.24).
 *
 * @param mode what the browser does with a script the policy does not know; {@code ENFORCE} unless set
 */
@ConfigurationProperties(prefix = "filemanagement.csp")
public record CspProperties(Mode mode) {

    public enum Mode {
        /** It is stopped, and reported. */
        ENFORCE,
        /** It runs, and is reported: the way to find out what enforcing would stop. */
        REPORT_ONLY,
        /** No header. */
        OFF
    }

    public CspProperties {
        mode = mode == null ? Mode.ENFORCE : mode;
    }
}

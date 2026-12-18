package com.hnp.filemanagement.webdav;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the WebDAV network drive surface ({@code /dav/**}, roadmap 13.19).
 */
@ConfigurationProperties(prefix = "filemanagement.webdav")
public record WebDavProperties(
        boolean enabled,
        boolean requireHttps,
        int maxListing,
        int scratchRetentionHours,
        int defaultLockSeconds
) {
    public WebDavProperties {
        if (maxListing < 10) {
            maxListing = 5000;
        }
        if (scratchRetentionHours < 1) {
            scratchRetentionHours = 24;
        }
        if (defaultLockSeconds < 60) {
            defaultLockSeconds = 3600;
        }
    }
}

package com.hnp.filemanagement.webdav;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * Configuration for the WebDAV network drive surface ({@code /dav/**}, roadmap 13.19).
 *
 * @param scratchQuota how much one user's temporary files may take together (default 5 GB)
 */
@ConfigurationProperties(prefix = "filemanagement.webdav")
public record WebDavProperties(
        boolean enabled,
        boolean requireHttps,
        int maxListing,
        int scratchRetentionHours,
        int defaultLockSeconds,
        DataSize scratchQuota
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
        if (scratchQuota == null || scratchQuota.toBytes() < 1) {
            scratchQuota = DataSize.ofGigabytes(5);
        }
    }
}

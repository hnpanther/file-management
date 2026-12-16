package com.hnp.filemanagement.file.domain;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * File check-out / locking timeouts (roadmap 13.4).
 *
 * <p>Every lock carries an expiry so a user who forgets to check in or goes on leave can never
 * block a file indefinitely.
 *
 * @param defaultHours      default check-out duration in hours when the caller does not choose one (1..720, default 24)
 * @param maxHours          maximum duration in hours allowed for a check-out or extension (1..720, default 168 = 7 days)
 * @param sweepEveryMinutes how often the background sweeper clears expired locks and records {@code FILE_LOCK_EXPIRED}
 */
@ConfigurationProperties(prefix = "filemanagement.locks")
public record FileLockProperties(
        Integer defaultHours,
        Integer maxHours,
        Integer sweepEveryMinutes) {

    public FileLockProperties {
        maxHours = maxHours == null ? 168 : Math.clamp(maxHours, 1, 720);
        int def = defaultHours == null ? 24 : Math.clamp(defaultHours, 1, 720);
        defaultHours = Math.min(def, maxHours);
        sweepEveryMinutes = sweepEveryMinutes == null ? 15 : Math.clamp(sweepEveryMinutes, 1, 1440);
    }
}

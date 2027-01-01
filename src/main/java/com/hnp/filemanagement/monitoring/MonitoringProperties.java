package com.hnp.filemanagement.monitoring;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * What is watched, and when it is worth an alert (roadmap 13.8). A number out of range is brought into it; nothing here
 * stops the application from starting.
 *
 * @param enabled             whether the application looks at itself each minute and tells of what it finds (true)
 * @param metricsToken        what Prometheus sends as its bearer token to read {@code /actuator/prometheus}; empty, nobody
 *                            may read it
 * @param diskWarnPercent     less than this much of a disk free is a warning (15)
 * @param diskCriticalPercent less than this is critical (5)
 * @param readingStuckHours   a new file whose contents have waited longer than this to be read is a warning (24)
 * @param tikaDownMinutes     Tika not answering for longer than this is a warning (15)
 * @param errorWindowMinutes  the requests of this many last minutes are what the error rate is taken over (5)
 * @param errorPercent        this share of them failing with a 5xx, or more, is a warning (5)
 * @param errorMinimum        ... and at least this many of them (10), so that one failure in a quiet night is not one
 * @param backupDirectory     where the completed backups are, one directory each (docs/backup.md); empty, not watched
 * @param backupMaxAgeHours   the newest of them older than this is a warning (26: a nightly backup, and two hours)
 * @param restoreMaxAgeDays   the newest {@code RESTORE-VERIFIED} marker older than this is a warning (35: monthly drill); 0 disables
 * @param remindHours         an alert that stands is told again after this long (24); 0 never
 * @param retentionDays       how long a closed alert is kept (365); 0 for ever
 */
@ConfigurationProperties(prefix = "filemanagement.monitoring")
public record MonitoringProperties(Boolean enabled, String metricsToken, Integer diskWarnPercent, Integer diskCriticalPercent,
                                   Integer readingStuckHours, Integer tikaDownMinutes, Integer errorWindowMinutes,
                                   Integer errorPercent, Integer errorMinimum, String backupDirectory,
                                   Integer backupMaxAgeHours, Integer restoreMaxAgeDays,
                                   Integer remindHours, Integer retentionDays) {

    public MonitoringProperties {
        enabled = enabled == null || enabled;
        metricsToken = metricsToken == null ? "" : metricsToken.strip();
        diskWarnPercent = within(diskWarnPercent, 15, 1, 90);
        diskCriticalPercent = Math.min(diskWarnPercent, within(diskCriticalPercent, 5, 0, 90));
        readingStuckHours = within(readingStuckHours, 24, 1, 8760);
        tikaDownMinutes = within(tikaDownMinutes, 15, 0, 10080);
        errorWindowMinutes = within(errorWindowMinutes, 5, 1, 60);
        errorPercent = within(errorPercent, 5, 1, 100);
        errorMinimum = within(errorMinimum, 10, 1, 1_000_000);
        backupDirectory = backupDirectory == null ? "" : backupDirectory.strip();
        backupMaxAgeHours = within(backupMaxAgeHours, 26, 1, 8760);
        restoreMaxAgeDays = within(restoreMaxAgeDays, 35, 0, 3650);
        remindHours = within(remindHours, 24, 0, 8760);
        retentionDays = within(retentionDays, 365, 0, 3650);
    }

    /** As shipped, everything unset. */
    public static MonitoringProperties defaults() {
        return new MonitoringProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static int within(Integer value, int otherwise, int least, int most) {
        return value == null ? otherwise : Math.clamp(value, least, most);
    }

    /** Never the token. */
    @Override
    public String toString() {
        return "MonitoringProperties[enabled=" + enabled + ", metricsToken=" + (metricsToken.isEmpty() ? "none" : "set")
                + ", backupDirectory=" + backupDirectory + "]";
    }
}

package com.hnp.filemanagement.doccontrol;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the self-contained Integrated Management System (IMS) module (roadmap Phase 8).
 *
 * <p>When {@code enabled} is {@code false}, all {@code /document-control/**} routes return 404 and the IMS sidebar
 * section is hidden, while the recycle-bin purge guard stays active so files of controlled documents
 * are never permanently purged (roadmap 8.13 #10).
 */
@ConfigurationProperties(prefix = "filemanagement.document-control")
public record DocControlProperties(
        boolean enabled,
        int notificationRetentionDays
) {
    public DocControlProperties {
        if (notificationRetentionDays < 0) {
            notificationRetentionDays = 180;
        }
    }
}

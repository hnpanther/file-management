package com.hnp.filemanagement.ims;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration for the self-contained Integrated Management System (IMS) module (roadmap Phase 8).
 *
 * <p>When {@code enabled} is {@code false}, all {@code /ims/**} routes return 404 and the IMS sidebar
 * section is hidden, while the recycle-bin purge guard stays active so previously linked evidence
 * files are never permanently purged (roadmap 8.13 #10).
 */
@ConfigurationProperties(prefix = "filemanagement.ims")
public record ImsProperties(
        boolean enabled,
        Integer reportFolderId,
        boolean enforceVerifierIndependence,
        int effectivenessMinScore,
        int notificationRetentionDays
) {
    public ImsProperties {
        if (effectivenessMinScore < 0 || effectivenessMinScore > 100) {
            effectivenessMinScore = 70;
        }
        if (notificationRetentionDays < 0) {
            notificationRetentionDays = 180;
        }
    }
}

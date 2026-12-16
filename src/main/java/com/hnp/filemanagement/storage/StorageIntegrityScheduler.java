package com.hnp.filemanagement.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled trigger for {@link StorageIntegrityService} (roadmap 13.2).
 *
 * <p>Does nothing while {@code filemanagement.storage.integrity-check.enabled} is {@code false}
 * (the default). When enabled, runs on {@code filemanagement.storage.integrity-check.cron} in the
 * installation's configured time zone.
 */
@Component
public class StorageIntegrityScheduler {

    private static final Logger logger = LoggerFactory.getLogger(StorageIntegrityScheduler.class);

    private final StorageIntegrityService service;

    public StorageIntegrityScheduler(StorageIntegrityService service) {
        this.service = service;
    }

    @Scheduled(cron = "${filemanagement.storage.integrity-check.cron:0 0 2 * * *}",
            zone = "${filemanagement.time-zone:Asia/Tehran}")
    public void runScheduledCheck() {
        if (!service.isScheduledEnabled()) {
            return;
        }
        try {
            service.runScheduled();
        } catch (RuntimeException e) {
            logger.error("scheduled storage integrity check failed", e);
        }
    }
}

package com.hnp.filemanagement.file.domain;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Periodically clears expired file check-out locks and records {@link FileEvent#FILE_LOCK_EXPIRED}
 * (roadmap 13.4).
 */
@Component
public class FileLockSweeper {

    private static final Logger logger = LoggerFactory.getLogger(FileLockSweeper.class);

    private final FileLockService fileLockService;

    public FileLockSweeper(FileLockService fileLockService) {
        this.fileLockService = fileLockService;
    }

    @Scheduled(initialDelayString = "${filemanagement.locks.sweep-every-minutes:15}",
            fixedDelayString = "${filemanagement.locks.sweep-every-minutes:15}",
            timeUnit = TimeUnit.MINUTES)
    public void sweep() {
        try {
            fileLockService.sweepExpiredLocks();
        } catch (RuntimeException e) {
            logger.error("file lock expiry sweep failed", e);
        }
    }
}

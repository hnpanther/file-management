package com.hnp.filemanagement.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Periodic SHA-256 storage integrity verification / scrubber (roadmap 13.2).
 *
 * <p>Disabled by default so background I/O never starts unexpectedly; enable via
 * {@code FILEMANAGEMENT_STORAGE_INTEGRITY_CHECK_ENABLED=true} or trigger on demand from
 * {@code /reports/integrity}.
 *
 * @param enabled          whether the scheduled background scrubber runs (default {@code false})
 * @param cron             cron expression in the installation time zone (default daily at 02:00)
 * @param batchSize        revisions fetched per batch (1..1000, default 100)
 * @param maxBatchesPerRun maximum batches scanned per scheduled run (1..10000, default 50); a full
 *                         manual scan ignores this cap and checks every revision
 */
@ConfigurationProperties(prefix = "filemanagement.storage.integrity-check")
public record StorageIntegrityProperties(
        Boolean enabled,
        String cron,
        Integer batchSize,
        Integer maxBatchesPerRun) {

    public StorageIntegrityProperties {
        enabled = enabled != null && enabled;
        cron = cron == null || cron.isBlank() ? "0 0 2 * * *" : cron.trim();
        batchSize = batchSize == null ? 100 : Math.clamp(batchSize, 1, 1000);
        maxBatchesPerRun = maxBatchesPerRun == null ? 50 : Math.clamp(maxBatchesPerRun, 1, 10000);
    }
}

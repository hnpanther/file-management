package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.shared.config.FileManagementProperties;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.exception.StorageUnavailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Background worker that drains due rows from {@code storage_removal} (issues 189, 190).
 *
 * <p>Runs outside any database transaction during storage I/O so an object-store outage or slow
 * delete never holds a JDBC connection. On {@link StorageUnavailableException} the round stops at
 * once and leaves the row untouched for the next scheduled run; on any other failure the row's
 * attempt counter and backoff schedule ({@code 1m, 5m, 30m, 2h, 6h}) advance so it is retried
 * without spinning; if the row is still referenced in the database, bytes are never touched and
 * an error is logged.
 */
@Service
public class BlobRemovalWorker {

    private static final Logger logger = LoggerFactory.getLogger(BlobRemovalWorker.class);

    static final int BATCH_SIZE = 100;

    static final List<Duration> BACKOFF = List.of(
            Duration.ofMinutes(1),
            Duration.ofMinutes(5),
            Duration.ofMinutes(30),
            Duration.ofHours(2),
            Duration.ofHours(6));

    private final BlobRemovals removals;
    private final BlobStore blobStore;
    private final FileManagementProperties properties;
    private final Clock clock;

    public BlobRemovalWorker(BlobRemovals removals, BlobStore blobStore,
                             FileManagementProperties properties, Clock clock) {
        this.removals = removals;
        this.blobStore = blobStore;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${filemanagement.storage.removal-every-ms:60000}",
            initialDelayString = "${filemanagement.storage.removal-every-ms:60000}")
    public void scheduledRun() {
        if (!properties.storage().removalEnabled()) {
            return;
        }
        try {
            processDue();
        } catch (RuntimeException e) {
            logger.error("deferred blob removal failed; the next run tries again", e);
        }
    }

    /**
     * Processes all currently due {@code storage_removal} rows, stopping immediately on a storage
     * outage.
     *
     * @return how many queued rows were completed and removed from {@code storage_removal}
     */
    public int processDue() {
        int completed = 0;
        Set<Integer> skipped = new HashSet<>();
        while (true) {
            Instant now = Instant.now(clock);
            int limit = BATCH_SIZE + skipped.size();
            List<BlobRemovals.Entry> batch = removals.findDue(now, limit).stream()
                    .filter(entry -> !skipped.contains(entry.id()))
                    .limit(BATCH_SIZE)
                    .toList();
            if (batch.isEmpty()) {
                return completed;
            }
            for (BlobRemovals.Entry entry : batch) {
                if (removals.isStillReferenced(entry)) {
                    logger.error("storage_removal id={} (trash entry id={}, {} {}): still referenced in database "
                                    + "(fileInfoId={}, fileDetailsId={}); leaving bytes untouched",
                            entry.id(), entry.trashEntryId(), entry.kind(), entry.address(),
                            entry.fileInfoId(), entry.fileDetailsId());
                    skipped.add(entry.id());
                    continue;
                }
                try {
                    deleteBytes(entry);
                    removals.complete(entry.id());
                    completed++;
                } catch (ResourceNotFoundException alreadyGone) {
                    logger.info("storage_removal id={} (trash entry id={}): nothing stored at {}",
                            entry.id(), entry.trashEntryId(), entry.address());
                    removals.complete(entry.id());
                    completed++;
                } catch (StorageUnavailableException outage) {
                    logger.warn("storage_removal id={} (trash entry id={}): store unavailable for {}; "
                                    + "stopping this round for retry: {}",
                            entry.id(), entry.trashEntryId(), entry.address(), outage.getMessage());
                    return completed;
                } catch (RuntimeException e) {
                    int nextAttempts = entry.attempts() + 1;
                    Duration delay = backoffFor(nextAttempts);
                    Instant nextDueAt = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS).plus(delay);
                    removals.recordFailure(entry.id(), nextAttempts, nextDueAt, e.getClass().getSimpleName());
                    skipped.add(entry.id());
                    logger.error("storage_removal id={} (trash entry id={}): could not remove {} (attempt {}, next try in {}): {}",
                            entry.id(), entry.trashEntryId(), entry.address(), nextAttempts, delay, e.getMessage());
                }
            }
            if (batch.size() < BATCH_SIZE) {
                return completed;
            }
        }
    }

    private void deleteBytes(BlobRemovals.Entry entry) {
        if (entry.kind() == BlobRemovals.Kind.OBJECT) {
            blobStore.delete(StorageKey.of(entry.address()));
        } else {
            blobStore.deleteDirectory(entry.address());
        }
    }

    static Duration backoffFor(int attempt) {
        int index = Math.clamp(attempt - 1, 0, BACKOFF.size() - 1);
        return BACKOFF.get(index);
    }
}

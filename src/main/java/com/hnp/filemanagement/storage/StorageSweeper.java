package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.shared.config.FileManagementProperties;
import com.hnp.filemanagement.shared.exception.StorageUnavailableException;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * What is left when a request dies between writing bytes and committing the row that names them
 * (roadmap 2.3, {@code docs/issues.md} issue 3).
 *
 * <p>{@link StorageWriter} handles every failure the application lives to see: an exception, a
 * refused commit, a rollback. It cannot handle the process being killed, because there is nobody
 * left to run the undo - and that is the case this reads {@code file_storage_write} for. Each note
 * older than the timeout is settled against the only authority there is:
 *
 * <ul>
 *   <li>a revision claims the key - the transaction committed after all, so the bytes belong to
 *       it and only the note is stale;</li>
 *   <li>no revision claims it - nothing can ever read those bytes, so they are removed.</li>
 * </ul>
 *
 * <p>The timeout is what keeps it away from writes that are merely slow: a note is only considered
 * once it is older than any request could be. Nothing here walks the storage root - the notes are
 * the work list, and there are only ever as many as there are uploads in flight.
 */
@Service
public class StorageSweeper {

    private static final Logger logger = LoggerFactory.getLogger(StorageSweeper.class);

    private final FileStorageWriteRepository writes;
    private final FileDetailsRepository fileDetailsRepository;
    private final BlobStore blobStore;
    private final FileManagementProperties properties;
    private final Clock clock;
    private final StorageWriter writer;

    /** How long a note waits for a store that does not answer before it is given up, its key logged. */
    private static final Duration UNANSWERED = Duration.ofDays(7);

    public StorageSweeper(FileStorageWriteRepository writes, FileDetailsRepository fileDetailsRepository,
                          BlobStore blobStore, FileManagementProperties properties, Clock clock,
                          StorageWriter writer) {
        this.writer = writer;
        this.writes = writes;
        this.fileDetailsRepository = fileDetailsRepository;
        this.blobStore = blobStore;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * The scheduled run. The interval is read from the property directly rather than from
     * {@link FileManagementProperties} because an annotation is resolved before any binding
     * happens; the default here and the one in that record are the same number on purpose.
     */
    @Scheduled(initialDelayString = "${filemanagement.storage.sweep-every-minutes:15}",
            fixedDelayString = "${filemanagement.storage.sweep-every-minutes:15}",
            timeUnit = TimeUnit.MINUTES)
    public void scheduledSweep() {
        if (!properties.storage().sweepEnabled()) {
            return;
        }
        try {
            sweep();
        } catch (RuntimeException e) {
            // A scheduled method that throws is not run again by some schedulers and is silent in
            // all of them. This one has to come back in fifteen minutes and say why it did.
            logger.error("storage sweep failed", e);
        }
    }

    /**
     * Settles every note old enough to be settled, and answers how many orphaned blobs it removed.
     *
     * <p>A batch at a time, oldest first, so that a sweep after a long outage does not load every
     * note into memory. No transaction around the batch on purpose: each note is settled on its
     * own and settling it twice does the same thing as settling it once, so there is nothing for
     * a rollback to protect.
     *
     * <p>A write still under way is left alone, whatever its age ({@link StorageWriter#isUnderWay}). A store that does
     * not answer ends the sweep and keeps the note for the next one: its outage is what left the note, and dropping it
     * would leave the bytes for good. After {@link #UNANSWERED}, or when the store refuses the delete itself, the note
     * is removed and the key logged at ERROR, which is the one thing an operator can act on - kept, it would be read
     * again on every sweep for ever.
     */
    public int sweep() {
        Instant before = Instant.now(clock)
                .minus(Duration.ofMinutes(properties.storage().unfinishedAfterMinutes()));
        int batchSize = properties.storage().sweepBatchSize();

        int removed = 0;
        Set<Integer> underWay = new HashSet<>();
        List<FileStorageWrite> batch;
        do {
            // Past those still under way, which keep their place at the head of the order.
            int asked = batchSize + underWay.size();
            batch = writes.findStarted(before, PageRequest.of(0, asked)).stream()
                    .filter(write -> !underWay.contains(write.getId())).toList();
            for (FileStorageWrite write : batch) {
                // Asked before the revision is: a write that ends between the two is claimed, or was undone, by then.
                if (writer.isUnderWay(write.getStorageKey())) {
                    underWay.add(write.getId());
                    continue;
                }
                if (fileDetailsRepository.existsByStorageKey(write.getStorageKey())) {
                    // The transaction committed after all, and only the note is left over: the
                    // row names these bytes, so they are not orphans and must not be touched.
                    logger.info("unfinished write id={} is claimed by a revision; keeping the bytes",
                            write.getId());
                } else {
                    try {
                        if (removeOrphan(write.getStorageKey())) {
                            removed++;
                        }
                    } catch (StorageUnavailableException e) {
                        if (write.getCreatedAt().isAfter(Instant.now(clock).minus(UNANSWERED))) {
                            logger.warn("the store did not answer for the orphaned key={}; the sweep ends here and the"
                                    + " next tries again: {}", write.getStorageKey(), e.getMessage());
                            return removed;
                        }
                        logger.error("could not remove the orphaned key=" + write.getStorageKey() + "; given up", e);
                    }
                }
                writes.delete(write);
            }
            // A short batch is the last one. A full one means there may be more, and the notes
            // just settled are gone, so the next read starts where this one stopped.
        } while (!batch.isEmpty() && batch.size() >= batchSize);
        return removed;
    }

    private boolean removeOrphan(String storageKey) {
        StorageKey key;
        try {
            key = StorageKey.of(storageKey);
        } catch (RuntimeException e) {
            // A note nothing can act on. Removing it is right - the key was never storable, so
            // there are no bytes at it - but it has to be said out loud.
            logger.error("unfinished write names an impossible key=" + storageKey, e);
            return false;
        }
        try {
            if (!blobStore.exists(key)) {
                return false;
            }
            blobStore.delete(key);
        } catch (StorageUnavailableException e) {
            throw e;
        } catch (RuntimeException e) {
            logger.error("could not remove the orphaned key=" + storageKey, e);
            return false;
        }
        logger.warn("removed orphaned bytes at key={}: no revision claims them", storageKey);
        return true;
    }
}

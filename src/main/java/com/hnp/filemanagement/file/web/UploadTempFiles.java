package com.hnp.filemanagement.file.web;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Removes what an application that was killed left of the uploads it was receiving (roadmap 13.21): each upload
 * deletes its own temporary file, unless nobody is left to. Only files of the two kinds named here, directly in
 * {@link UploadTempDirectory}; the parts of an S3 upload and the drive's scratch files have sweeps of their own.
 *
 * <p>At the start everything older than the start goes - if no other application is using the directory, which a lock
 * on {@value #LOCK} says: exclusive for as long as it takes to ask, shared while it runs. Otherwise, and every hour,
 * only what nothing has written to for {@link #ABANDONED}.
 */
@Component
public class UploadTempFiles {

    private static final Logger logger = LoggerFactory.getLogger(UploadTempFiles.class);

    /** A form's file, as Tomcat names it. */
    static final String FORM_PARTS = "upload_*.tmp";
    /** A body {@link SpooledRequestBody} writes. */
    static final String BODIES = SpooledRequestBody.PREFIX + "*" + SpooledRequestBody.SUFFIX;

    static final String LOCK = ".uploads.lock";
    static final Duration ABANDONED = Duration.ofHours(24);

    private final UploadTempDirectory directory;
    private final Clock clock;
    private final Instant startedAt;
    private FileChannel lock;

    public UploadTempFiles(UploadTempDirectory directory, Clock clock) {
        this.directory = directory;
        this.clock = clock;
        this.startedAt = Instant.now(clock);
    }

    @EventListener(ApplicationReadyEvent.class)
    void atStart() {
        // Tomcat's own directory is new at every start, and a machine's is not ours to clean.
        if (directory.configured()) {
            sweep(onlyUser() ? startedAt : startedAt.minus(ABANDONED));
        }
    }

    @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT1H")
    void hourly() {
        if (directory.configured()) {
            sweep(Instant.now(clock).minus(ABANDONED));
        }
    }

    int sweep(Instant before) {
        int removed = 0;
        long bytes = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory.path(), "{" + FORM_PARTS + "," + BODIES + "}")) {
            for (Path file : files) {
                try {
                    if (Files.isRegularFile(file) && Files.getLastModifiedTime(file).toInstant().isBefore(before)) {
                        long size = Files.size(file);
                        Files.delete(file);
                        removed++;
                        bytes += size;
                    }
                } catch (IOException e) {
                    logger.warn("the abandoned upload {} could not be removed: {}", file, e.getMessage());
                }
            }
        } catch (IOException e) {
            logger.warn("{} could not be read for abandoned uploads: {}", directory.path(), e.getMessage());
        }
        if (removed > 0) {
            logger.info("removed {} abandoned uploads from {}, {} bytes", removed, directory.path(), bytes);
        }
        return removed;
    }

    /** Whether no other application uses the directory; from here on this one does. */
    private boolean onlyUser() {
        boolean alone = false;
        try {
            lock = FileChannel.open(directory.path().resolve(LOCK), StandardOpenOption.CREATE, StandardOpenOption.READ,
                    StandardOpenOption.WRITE);
            FileLock exclusive = lock.tryLock();
            if (exclusive != null) {
                alone = true;
                exclusive.release();
            }
            lock.tryLock(0, Long.MAX_VALUE, true);
        } catch (IOException | OverlappingFileLockException e) {
            logger.debug("the lock of {} was not taken: {}", directory.path(), e.toString());
        }
        return alone;
    }

    @PreDestroy
    void release() throws IOException {
        if (lock != null) {
            lock.close();
        }
    }
}

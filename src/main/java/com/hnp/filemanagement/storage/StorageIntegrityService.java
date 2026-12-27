package com.hnp.filemanagement.storage;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Periodic and on-demand SHA-256 storage integrity scrubber (roadmap 13.2).
 *
 * <p>Streams stored bytes through {@link BlobStore#open(StorageKey)} using a fixed 64 KiB buffer
 * (never buffering whole files in memory and never holding a database transaction open while
 * reading storage) and verifies the digest against {@code file_details.checksum_sha256}.
 *
 * <p>Incremental scheduled runs resume from the previous completed run's cursor
 * ({@code last_file_details_id}) and wrap back to {@code 0} once the end of {@code file_details}
 * is reached, bounding nightly I/O on large repositories. Manual runs can request either an
 * incremental pass or a complete full scan.
 */
@Service
public class StorageIntegrityService {

    private static final Logger logger = LoggerFactory.getLogger(StorageIntegrityService.class);

    public static final int MAX_REPORT_FINDINGS = 100;

    private final FileDetailsRepository fileDetailsRepository;
    private final StorageIntegrityRunRepository runRepository;
    private final StorageIntegrityFindingRepository findingRepository;
    private final UserRepository userRepository;
    private final ActionHistoryService actionHistoryService;
    private final BlobStore blobStore;
    private final StorageIntegrityProperties properties;
    private final TransactionTemplate transactions;
    private final Clock clock;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean stopping;
    /** Two: the second only to learn that the first is still running, and to say so. */
    private final ExecutorService manualRuns = Executors.newFixedThreadPool(2,
            Thread.ofPlatform().daemon().name("storage-integrity-", 1).factory());

    public StorageIntegrityService(FileDetailsRepository fileDetailsRepository,
                                   StorageIntegrityRunRepository runRepository,
                                   StorageIntegrityFindingRepository findingRepository,
                                   UserRepository userRepository,
                                   ActionHistoryService actionHistoryService,
                                   BlobStore blobStore,
                                   StorageIntegrityProperties properties,
                                   PlatformTransactionManager transactionManager,
                                   Clock clock) {
        this.fileDetailsRepository = fileDetailsRepository;
        this.runRepository = runRepository;
        this.findingRepository = findingRepository;
        this.userRepository = userRepository;
        this.actionHistoryService = actionHistoryService;
        this.blobStore = blobStore;
        this.properties = properties;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** Immutable snapshot of a completed (or skipped) scrubbing run. */
    public record Summary(
            Integer runId,
            StorageIntegrityRun.TriggerKind triggerKind,
            StorageIntegrityRun.Status status,
            boolean fullScan,
            Instant startedAt,
            Instant finishedAt,
            int checkedCount,
            int okCount,
            int missingCount,
            int mismatchCount,
            int skippedCount,
            int lastFileDetailsId,
            boolean alreadyRunning) {

        public int totalIssues() {
            return missingCount + mismatchCount;
        }
    }

    /** One defect row for reports and diagnostics. */
    public record Finding(
            int id,
            Integer fileInfoId,
            Integer fileDetailsId,
            String fileName,
            Integer version,
            String storageKey,
            StorageIntegrityFinding.FindingKind kind,
            String expectedSha256,
            String actualSha256,
            String detail,
            Instant detectedAt) {
    }

    public boolean isScheduledEnabled() {
        return properties.enabled();
    }

    public boolean isRunning() {
        return running.get();
    }

    @PreDestroy
    void stop() {
        stopping = true;
        manualRuns.shutdown();
    }

    /**
     * Starts an on-demand check off the request - a full one reads every stored byte, hours of it on a large store -
     * and waits for it no longer than {@code patience}. The summary if it was done by then, else empty: it goes on, and
     * the report shows it when it ends.
     */
    public Optional<Summary> startManual(int principalId, boolean fullScan, Duration patience) {
        Future<Summary> run = manualRuns.submit(() -> {
            try {
                return runManual(principalId, fullScan);
            } catch (RuntimeException e) {
                logger.error("manual storage integrity check failed", e);
                throw e;
            }
        });
        try {
            return Optional.of(run.get(patience.toMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (ExecutionException e) {
            throw new IllegalStateException("the storage integrity check failed", e.getCause());
        }
    }

    /** Runs one incremental scheduled pass; returns empty if disabled or another run is already active. */
    public Optional<Summary> runScheduled() {
        if (!properties.enabled()) {
            return Optional.empty();
        }
        return Optional.of(execute(StorageIntegrityRun.TriggerKind.SCHEDULED, null, false));
    }

    /** Runs an on-demand verification triggered by an operator (works even when scheduled scrubbing is disabled). */
    public Summary runManual(int principalId, boolean fullScan) {
        Summary summary = execute(StorageIntegrityRun.TriggerKind.MANUAL, principalId, fullScan);
        if (!summary.alreadyRunning()) {
            transactions.executeWithoutResult(status -> actionHistoryService.saveActionHistory(
                    EntityEnum.FileDetails,
                    summary.runId() != null ? summary.runId() : 0,
                    ActionEnum.UPDATE_VALUES,
                    principalId,
                    "RUN INTEGRITY CHECK",
                    "integrity check runId=" + summary.runId()
                            + " fullScan=" + fullScan
                            + " checked=" + summary.checkedCount()
                            + " ok=" + summary.okCount()
                            + " missing=" + summary.missingCount()
                            + " mismatch=" + summary.mismatchCount()
                            + " skipped=" + summary.skippedCount()));
        }
        return summary;
    }

    /** Most recent recorded run, if any. */
    @Transactional(readOnly = true)
    public Optional<Summary> latestRun() {
        return runRepository.findTopByOrderByStartedAtDescIdDesc().map(StorageIntegrityService::toSummary);
    }

    /** Findings recorded during the specified run, newest first. */
    @Transactional(readOnly = true)
    public List<Finding> findingsOf(int runId) {
        return findingRepository.findByRunIdOrderByIdDesc(runId, PageRequest.of(0, MAX_REPORT_FINDINGS))
                .stream()
                .map(f -> new Finding(
                        f.getId(),
                        f.getFileInfoId(),
                        f.getFileDetails() != null ? f.getFileDetails().getId() : null,
                        f.getFileName(),
                        f.getVersion(),
                        f.getStorageKey(),
                        f.getFindingKind(),
                        f.getExpectedSha256(),
                        f.getActualSha256(),
                        f.getDetail(),
                        f.getDetectedAt()))
                .toList();
    }

    // ------------------------------------------------------------------ core scrubber

    private Summary execute(StorageIntegrityRun.TriggerKind triggerKind, Integer principalId, boolean fullScan) {
        if (!running.compareAndSet(false, true)) {
            logger.info("storage integrity check already running; skipping {} trigger", triggerKind);
            Instant now = Instant.now(clock);
            return new Summary(null, triggerKind, StorageIntegrityRun.Status.RUNNING, fullScan,
                    now, null, 0, 0, 0, 0, 0, 0, true);
        }
        try {
            return doRun(triggerKind, principalId, fullScan);
        } finally {
            running.set(false);
        }
    }

    private Summary doRun(StorageIntegrityRun.TriggerKind triggerKind, Integer principalId, boolean fullScan) {
        Instant startedAt = Instant.now(clock);
        int startAfterId = fullScan ? 0 : resumeCursor();
        final int initialCursor = startAfterId;
        int batchSize = properties.batchSize();
        int maxBatches = fullScan ? Integer.MAX_VALUE : properties.maxBatchesPerRun();

        StorageIntegrityRun run = transactions.execute(status -> {
            StorageIntegrityRun entity = new StorageIntegrityRun();
            entity.setStartedAt(startedAt);
            entity.setTriggerKind(triggerKind);
            if (principalId != null) {
                entity.setTriggeredBy(userRepository.getReferenceById(principalId));
            }
            entity.setStatus(StorageIntegrityRun.Status.RUNNING);
            entity.setFullScan(fullScan);
            entity.setLastFileDetailsId(initialCursor);
            return runRepository.save(entity);
        });
        int runId = run.getId();

        int checked = 0;
        int ok = 0;
        int missing = 0;
        int mismatch = 0;
        int skipped = 0;
        int cursor = startAfterId;
        boolean reachedEnd = false;

        try {
            int batches = 0;
            while (!stopping && batches < maxBatches) {
                int currentCursor = cursor;
                List<Integer> ids = fileDetailsRepository.findIdsAfter(currentCursor, PageRequest.of(0, batchSize));
                if (ids.isEmpty()) {
                    // Wrap cursor back to 0 when we reach the end so the next scheduled run starts a fresh pass.
                    reachedEnd = true;
                    if (!fullScan && startAfterId > 0 && checked == 0) {
                        // Previous run stopped at the very last row; wrap immediately and scan from 0 now.
                        cursor = 0;
                        startAfterId = 0;
                        reachedEnd = false;
                        continue;
                    }
                    cursor = 0;
                    break;
                }
                batches++;

                for (int id : ids) {
                    if (stopping) {
                        break;
                    }
                    cursor = id;
                    Outcome outcome = verifyOne(runId, id);
                    switch (outcome) {
                        case OK -> {
                            checked++;
                            ok++;
                        }
                        case MISSING -> {
                            checked++;
                            missing++;
                        }
                        case MISMATCH -> {
                            checked++;
                            mismatch++;
                        }
                        case SKIPPED -> skipped++;
                        case GONE -> { }
                    }
                }

                if (ids.size() < batchSize) {
                    reachedEnd = true;
                    cursor = 0;
                    break;
                }
            }

            final int finalChecked = checked;
            final int finalOk = ok;
            final int finalMissing = missing;
            final int finalMismatch = mismatch;
            final int finalSkipped = skipped;
            final int finalCursor = reachedEnd ? 0 : cursor;
            final Instant finishedAt = Instant.now(clock);
            final String note = stopping ? "stopped before completion"
                    : reachedEnd ? "completed pass through end of revisions" : "completed batch window";

            StorageIntegrityRun completed = transactions.execute(status -> {
                StorageIntegrityRun entity = runRepository.findById(runId).orElseThrow();
                entity.setFinishedAt(finishedAt);
                entity.setStatus(StorageIntegrityRun.Status.COMPLETED);
                entity.setCheckedCount(finalChecked);
                entity.setOkCount(finalOk);
                entity.setMissingCount(finalMissing);
                entity.setMismatchCount(finalMismatch);
                entity.setSkippedCount(finalSkipped);
                entity.setLastFileDetailsId(finalCursor);
                entity.setNote(note);
                return runRepository.save(entity);
            });

            if (finalMissing > 0 || finalMismatch > 0) {
                logger.error("storage integrity run id={} ({}) finished with issues: checked={}, ok={}, missing={}, mismatch={}, skipped={}",
                        runId, triggerKind, finalChecked, finalOk, finalMissing, finalMismatch, finalSkipped);
            } else {
                logger.info("storage integrity run id={} ({}) finished clean: checked={}, ok={}, skipped={}",
                        runId, triggerKind, finalChecked, finalOk, finalSkipped);
            }
            return toSummary(completed);
        } catch (RuntimeException e) {
            final int finalChecked = checked;
            final int finalOk = ok;
            final int finalMissing = missing;
            final int finalMismatch = mismatch;
            final int finalSkipped = skipped;
            final int finalCursor = cursor;
            final Instant finishedAt = Instant.now(clock);
            transactions.executeWithoutResult(status -> {
                StorageIntegrityRun entity = runRepository.findById(runId).orElseThrow();
                entity.setFinishedAt(finishedAt);
                entity.setStatus(StorageIntegrityRun.Status.FAILED);
                entity.setCheckedCount(finalChecked);
                entity.setOkCount(finalOk);
                entity.setMissingCount(finalMissing);
                entity.setMismatchCount(finalMismatch);
                entity.setSkippedCount(finalSkipped);
                entity.setLastFileDetailsId(finalCursor);
                entity.setNote(truncate(e.getMessage(), 500));
                runRepository.save(entity);
            });
            logger.error("storage integrity run id={} failed", runId, e);
            throw e;
        }
    }

    private int resumeCursor() {
        return runRepository.findTopByStatusOrderByStartedAtDescIdDesc(StorageIntegrityRun.Status.COMPLETED)
                .map(StorageIntegrityRun::getLastFileDetailsId)
                .orElse(0);
    }

    private enum Outcome { OK, MISSING, MISMATCH, SKIPPED, GONE }

    private Outcome verifyOne(int runId, int fileDetailsId) {
        Optional<RevisionSnapshot> snapshot = transactions.execute(status ->
                fileDetailsRepository.findByIdWithFileInfo(fileDetailsId)
                        .map(fd -> new RevisionSnapshot(
                                fd.getId(),
                                fd.getFileInfo().getId(),
                                fd.getFileName(),
                                fd.getVersion(),
                                fd.getStorageKey(),
                                fd.getChecksumSha256())));
        if (snapshot.isEmpty()) {
            return Outcome.GONE;
        }
        RevisionSnapshot rev = snapshot.get();
        if (rev.expectedSha256() == null || rev.expectedSha256().isBlank()) {
            return Outcome.SKIPPED;
        }

        StorageKey key;
        try {
            key = StorageKey.of(rev.storageKey());
        } catch (RuntimeException e) {
            logger.error("storage integrity: revision id={} has invalid storage key={}", rev.fileDetailsId(), rev.storageKey());
            return recordFinding(runId, rev, StorageIntegrityFinding.FindingKind.READ_ERROR, null, "invalid storage key") ? Outcome.MISMATCH : Outcome.GONE;
        }

        String actualSha256;
        try {
            actualSha256 = computeSha256(key);
        } catch (ResourceNotFoundException e) {
            logger.error("storage integrity: MISSING bytes for fileDetails id={} (file='{}', v{}, key={})",
                    rev.fileDetailsId(), rev.fileName(), rev.version(), rev.storageKey());
            return recordFinding(runId, rev, StorageIntegrityFinding.FindingKind.MISSING, null, "stored blob not found") ? Outcome.MISSING : Outcome.GONE;
        } catch (IOException | RuntimeException e) {
            logger.error("storage integrity: READ_ERROR for fileDetails id={} (file='{}', v{}, key={}): {}",
                    rev.fileDetailsId(), rev.fileName(), rev.version(), rev.storageKey(), e.getMessage());
            return recordFinding(runId, rev, StorageIntegrityFinding.FindingKind.READ_ERROR, null, truncate(e.getMessage(), 500)) ? Outcome.MISMATCH : Outcome.GONE;
        }

        if (!rev.expectedSha256().equalsIgnoreCase(actualSha256)) {
            logger.error("storage integrity: SHA-256 MISMATCH for fileDetails id={} (file='{}', v{}, key={}): expected={}, actual={}",
                    rev.fileDetailsId(), rev.fileName(), rev.version(), rev.storageKey(), rev.expectedSha256(), actualSha256);
            return recordFinding(runId, rev, StorageIntegrityFinding.FindingKind.MISMATCH, actualSha256,
                    "stored bytes do not match recorded SHA-256") ? Outcome.MISMATCH : Outcome.GONE;
        }
        return Outcome.OK;
    }

    /** @return false when the revision was purged while its bytes were read: its bytes are gone because it is (issue 169) */
    private boolean recordFinding(int runId, RevisionSnapshot rev, StorageIntegrityFinding.FindingKind kind,
                                  String actualSha256, String detail) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            // Held against a purge until the finding that names it is written.
            if (fileDetailsRepository.holdRow(rev.fileDetailsId()).isEmpty()) {
                logger.info("storage integrity: revision id={} was purged meanwhile; nothing is recorded", rev.fileDetailsId());
                return false;
            }
            StorageIntegrityFinding finding = new StorageIntegrityFinding();
            finding.setRun(runRepository.getReferenceById(runId));
            finding.setFileDetails(fileDetailsRepository.getReferenceById(rev.fileDetailsId()));
            finding.setFileInfoId(rev.fileInfoId());
            finding.setFileName(truncate(rev.fileName(), 255));
            finding.setVersion(rev.version());
            finding.setStorageKey(truncate(rev.storageKey(), 500));
            finding.setFindingKind(kind);
            finding.setExpectedSha256(rev.expectedSha256());
            finding.setActualSha256(actualSha256);
            finding.setDetail(truncate(detail, 500));
            finding.setDetectedAt(Instant.now(clock));
            findingRepository.save(finding);
            return true;
        }));
    }

    private String computeSha256(StorageKey key) throws IOException {
        MessageDigest digest = sha256();
        byte[] buffer = new byte[64 * 1024];
        try (InputStream in = blobStore.open(key).getInputStream()) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java runtime provides SHA-256", e);
        }
    }

    private static Summary toSummary(StorageIntegrityRun run) {
        return new Summary(
                run.getId(),
                run.getTriggerKind(),
                run.getStatus(),
                run.isFullScan(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getCheckedCount(),
                run.getOkCount(),
                run.getMissingCount(),
                run.getMismatchCount(),
                run.getSkippedCount(),
                run.getLastFileDetailsId(),
                false);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private record RevisionSnapshot(int fileDetailsId, int fileInfoId, String fileName, int version,
                                    String storageKey, String expectedSha256) {
    }
}

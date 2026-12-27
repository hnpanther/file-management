package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Bin;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import jakarta.persistence.EntityManager;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.JalaliDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * File check-out / check-in locking (roadmap 13.4).
 *
 * <p><b>Why files never stay permanently locked.</b> Every check-out carries an explicit expiry
 * ({@code checked_out_expires_at}, bounded by {@code filemanagement.locks.max-hours}). Two layers
 * ensure an abandoned lock (e.g. a user going on leave) never blocks a team:
 * <ol>
 *   <li><b>Lazy expiration:</b> any read, write check, or new check-out treats an expired lock as
 *       released immediately — colleagues do not wait for the background sweeper.</li>
 *   <li><b>Scheduled sweeper ({@link FileLockSweeper}):</b> periodically clears expired locks and
 *       records {@link FileEvent#FILE_LOCK_EXPIRED} in {@code file_history} so the timeline is complete.</li>
 *   <li><b>Force unlock:</b> holders of {@code FORCE_UNLOCK_FILE} or {@code ADMIN} (with folder write
 *       access) can break an active lock with an audit reason, recording {@link FileEvent#FILE_FORCE_UNLOCKED}.</li>
 * </ol>
 *
 * <p><b>Concurrency.</b> Every lock mutation acquires a row lock ({@code SELECT ... FOR UPDATE} via
 * {@code FileInfoRepository.lockAndReadFolderPath}) before inspecting or writing the lock columns,
 * preventing two users from checking out the same file simultaneously.
 *
 * <p><b>Downloads stay open.</b> Locking restricts mutations (new versions/formats, description,
 * visibility state, move, metadata edits, revision/file/folder-tree delete) to the lock holder;
 * reading, previewing, and downloading remain available to anyone with read access.
 */
@Service
@Transactional(readOnly = true)
public class FileLockService {

    private static final Logger logger = LoggerFactory.getLogger(FileLockService.class);

    private static final int SWEEP_BATCH_SIZE = 100;
    private static final int MAX_REASON_LENGTH = 250;

    private final FileInfoRepository fileInfoRepository;
    private final UserRepository userRepository;
    private final FolderAccessService folderAccessService;
    private final ActionHistoryService actionHistoryService;
    private final FileHistoryService fileHistoryService;
    private final FileLockProperties properties;
    private final JalaliDate jalali;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final FolderRepository folderRepository;
    private final EntityManager entityManager;

    public FileLockService(FileInfoRepository fileInfoRepository,
                           UserRepository userRepository,
                           FolderAccessService folderAccessService,
                           ActionHistoryService actionHistoryService,
                           FileHistoryService fileHistoryService,
                           FileLockProperties properties,
                           JalaliDate jalali,
                           Clock clock,
                           PlatformTransactionManager transactionManager,
                           FolderRepository folderRepository,
                           EntityManager entityManager) {
        this.folderRepository = folderRepository;
        this.entityManager = entityManager;
        this.fileInfoRepository = fileInfoRepository;
        this.userRepository = userRepository;
        this.folderAccessService = folderAccessService;
        this.actionHistoryService = actionHistoryService;
        this.fileHistoryService = fileHistoryService;
        this.properties = properties;
        this.jalali = jalali;
        this.clock = clock;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public FileLockProperties rules() {
        return properties;
    }

    // ------------------------------------------------------------------ queries

    /** Current lock status of a file (read access required). Expired locks appear as unlocked. */
    public FileLockDTO statusOf(int fileInfoId, int principalId) {
        FileInfo file = fileInfoRepository.findByIdWithFolderAndLock(fileInfoId)
                .orElseThrow(() -> new ResourceNotFoundException("file info not exists, id=" + fileInfoId));
        folderAccessService.requireReadAccess(folderAccessService.accessFor(principalId), file);
        return toDto(file, principalId, Instant.now(clock));
    }

    /** Converts a loaded {@link FileInfo} (whose {@code checkedOutBy} is fetched or null) into a {@link FileLockDTO}. */
    public FileLockDTO viewOf(FileInfo file, int principalId) {
        return toDto(file, principalId, Instant.now(clock));
    }

    // ------------------------------------------------------------------ commands

    /**
     * Checks out a file for exclusive editing for {@code durationHours} (or the configured default if null).
     *
     * <p>If an expired lock is still sitting on the row, it is cleanly expired and replaced in this
     * same transaction. If the caller already holds an active lock, the expiry and reason are refreshed.
     *
     * @throws FileLockedException (409) if actively locked by another user
     */
    @Transactional
    public FileLockDTO checkOut(int fileInfoId, Integer durationHours, String reason, int principalId) {
        int hours = resolveDurationHours(durationHours);
        FileInfo file = lockLiveFile(fileInfoId);
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), file);

        Instant now = Instant.now(clock);
        settleIfExpired(file, now);

        if (isActivelyLocked(file, now) && !file.getCheckedOutBy().getId().equals(principalId)) {
            throw lockedByOther(file);
        }

        boolean renewing = isActivelyLocked(file, now) && file.getCheckedOutBy().getId().equals(principalId);
        Instant expiresAt = now.plus(Duration.ofHours(hours));
        String cleanedReason = cleanReason(reason);

        User holder = userRepository.findById(principalId)
                .orElseThrow(() -> new ResourceNotFoundException("user not found, id=" + principalId));
        file.setCheckedOutBy(holder);
        if (!renewing) {
            file.setCheckedOutAt(now);
            file.setLockToken(UUID.randomUUID().toString());
        }
        file.setCheckedOutExpiresAt(expiresAt);
        if (cleanedReason != null || !renewing) {
            file.setLockReason(cleanedReason);
        }

        String detail = buildDetail("until " + expiresAt, file.getLockReason());
        FileEvent event = renewing ? FileEvent.FILE_LOCK_EXTENDED : FileEvent.FILE_CHECKED_OUT;
        fileHistoryService.record(event, file, detail, principalId);
        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, fileInfoId, ActionEnum.UPDATE_VALUES, principalId,
                renewing ? "EXTEND FILE LOCK" : "CHECK OUT FILE",
                (renewing ? "Extend lock on" : "Check out") + " file id=" + fileInfoId + " for " + hours + "h");
        logger.info("{} file id={} by user id={} until {}", renewing ? "extended lock on" : "checked out",
                fileInfoId, principalId, expiresAt);

        return toDto(file, principalId, now);
    }

    /**
     * Extends an active lock held by {@code principalId} to {@code now + durationHours} (capped by {@code maxHours}).
     */
    @Transactional
    public FileLockDTO extendLock(int fileInfoId, Integer durationHours, int principalId) {
        int hours = resolveDurationHours(durationHours);
        FileInfo file = lockLiveFile(fileInfoId);
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), file);

        Instant now = Instant.now(clock);
        settleIfExpired(file, now);

        if (!isActivelyLocked(file, now)) {
            throw new InvalidDataException("file id=" + fileInfoId + " is not currently checked out",
                    "file.lock.notLocked");
        }
        if (!file.getCheckedOutBy().getId().equals(principalId)) {
            throw lockedByOther(file);
        }

        Instant newExpiry = now.plus(Duration.ofHours(hours));
        file.setCheckedOutExpiresAt(newExpiry);

        String detail = buildDetail("until " + newExpiry, file.getLockReason());
        fileHistoryService.record(FileEvent.FILE_LOCK_EXTENDED, file, detail, principalId);
        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, fileInfoId, ActionEnum.UPDATE_VALUES, principalId,
                "EXTEND FILE LOCK", "Extend lock on file id=" + fileInfoId + " until " + newExpiry);
        logger.info("extended lock on file id={} by user id={} until {}", fileInfoId, principalId, newExpiry);

        return toDto(file, principalId, now);
    }

    /**
     * Releases (checks in) a lock held by {@code principalId}.
     */
    @Transactional
    public void checkIn(int fileInfoId, int principalId) {
        FileInfo file = lockLiveFile(fileInfoId);
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), file);

        Instant now = Instant.now(clock);
        if (settleIfExpired(file, now)) {
            return;
        }
        if (!isActivelyLocked(file, now)) {
            throw new InvalidDataException("file id=" + fileInfoId + " is not currently checked out",
                    "file.lock.notLocked");
        }
        if (!file.getCheckedOutBy().getId().equals(principalId)) {
            throw lockedByOther(file);
        }

        clearLockColumns(file);
        fileHistoryService.record(FileEvent.FILE_CHECKED_IN, file, null, principalId);
        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, fileInfoId, ActionEnum.UPDATE_VALUES, principalId,
                "CHECK IN FILE", "Check in file id=" + fileInfoId);
        logger.info("checked in file id={} by user id={}", fileInfoId, principalId);
    }

    /**
     * Breaks an active lock regardless of who holds it — intended for {@code FORCE_UNLOCK_FILE} or {@code ADMIN}.
     * Always records who held the lock and why it was broken in both {@code file_history} and {@code action_history}.
     */
    @Transactional
    public void forceUnlock(int fileInfoId, String reason, int principalId) {
        FileInfo file = lockLiveFile(fileInfoId);
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), file);

        Instant now = Instant.now(clock);
        if (settleIfExpired(file, now)) {
            return;
        }
        if (!isActivelyLocked(file, now)) {
            throw new InvalidDataException("file id=" + fileInfoId + " is not currently checked out",
                    "file.lock.notLocked");
        }

        String previousHolder = file.getCheckedOutBy().getUsername();
        String cleanedReason = cleanReason(reason);
        clearLockColumns(file);

        String detail = buildDetail("holder: " + previousHolder, cleanedReason);
        fileHistoryService.record(FileEvent.FILE_FORCE_UNLOCKED, file, detail, principalId);
        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, fileInfoId, ActionEnum.UPDATE_VALUES, principalId,
                "FORCE UNLOCK FILE", "Force unlock file id=" + fileInfoId + " (previous holder=" + previousHolder
                        + (cleanedReason != null ? ", reason=" + cleanedReason : "") + ")");
        logger.warn("force-unlocked file id={} (previous holder={}) by user id={}",
                fileInfoId, previousHolder, principalId);
    }

    // ------------------------------------------------------------------ write-path guards

    /**
     * Enforces that {@code file} is not actively checked out by another user.
     *
     * <p>Called inside every mutating transaction (new version/format, description, state, move,
     * metadata, delete). If a lock on the file has already expired, it is lazily expired right here
     * so colleagues are never blocked waiting for the background sweeper.
     *
     * @throws FileLockedException (409) if actively locked by someone other than {@code principalId}
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireNotLockedByOther(FileInfo file, int principalId) {
        if (file.getCheckedOutBy() == null) {
            return;
        }
        Instant now = Instant.now(clock);
        if (settleIfExpired(file, now)) {
            return;
        }
        if (!file.getCheckedOutBy().getId().equals(principalId)) {
            throw lockedByOther(file);
        }
    }

    /**
     * Releases the lock automatically when the lock holder uploads a new version/format with
     * {@code releaseLock == true}, in the same transaction as the upload.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void autoCheckInIfHolder(FileInfo file, int principalId) {
        if (file.getCheckedOutBy() == null) {
            return;
        }
        Instant now = Instant.now(clock);
        if (settleIfExpired(file, now)) {
            return;
        }
        if (file.getCheckedOutBy().getId().equals(principalId)) {
            clearLockColumns(file);
            fileHistoryService.record(FileEvent.FILE_CHECKED_IN, file, "auto check-in on upload", principalId);
            actionHistoryService.saveActionHistory(EntityEnum.FileInfo, file.getId(), ActionEnum.UPDATE_VALUES,
                    principalId, "CHECK IN FILE", "Auto check-in file id=" + file.getId() + " on new version upload");
        }
    }

    /** Clears any lock on a file being moved into the recycle bin so binned files never appear checked out. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void clearOnBin(FileInfo file) {
        if (file.getCheckedOutBy() != null) {
            clearLockColumns(file);
        }
    }

    /** {@link #clearOnBin} for every file of a folder that goes to the recycle bin. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void clearUnderOnBin(String folderPath) {
        fileInfoRepository.clearLocksUnder(folderPath);
    }

    /**
     * Refuses deleting a folder tree if any file beneath {@code folderPath} is actively checked out
     * by another user.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireSubtreeUnlocked(String folderPath, int principalId) {
        Instant now = Instant.now(clock);
        List<FileInfo> locked = fileInfoRepository.findActivelyLockedByOtherUnder(
                folderPath, principalId, now, PageRequest.of(0, 1));
        if (!locked.isEmpty()) {
            FileInfo file = locked.getFirst();
            String holder = file.getCheckedOutBy().getUsername();
            Instant expiresAt = file.getCheckedOutExpiresAt();
            throw new FileLockedException(
                    file.getId(), holder, expiresAt,
                    "cannot delete folder: file '" + file.getFileName() + "' (id=" + file.getId()
                            + ") is checked out by " + holder + " until " + expiresAt,
                    "folder.delete.containsLockedFile",
                    file.getFileName(), holder, jalali.format(expiresAt));
        }
    }

    // ------------------------------------------------------------------ background expiration sweeper

    /**
     * Clears every lock whose {@code checked_out_expires_at <= now}, recording
     * {@link FileEvent#FILE_LOCK_EXPIRED} in {@code file_history} for each one.
     *
     * @return number of expired locks cleared
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public int sweepExpiredLocks() {
        Instant now = Instant.now(clock);
        int cleared = 0;
        List<Integer> ids;
        do {
            ids = fileInfoRepository.findExpiredLockIds(now, PageRequest.of(0, SWEEP_BATCH_SIZE));
            for (Integer id : ids) {
                Boolean didClear = transactions.execute(status -> expireOne(id, now));
                if (Boolean.TRUE.equals(didClear)) {
                    cleared++;
                }
            }
        } while (ids.size() == SWEEP_BATCH_SIZE);
        if (cleared > 0) {
            logger.info("cleared {} expired file check-out lock(s)", cleared);
        }
        return cleared;
    }

    private boolean expireOne(int fileInfoId, Instant now) {
        Optional<String> path = fileInfoRepository.lockAndReadFolderPath(fileInfoId);
        if (path.isEmpty()) {
            return false;
        }
        Optional<FileInfo> found = fileInfoRepository.findByIdWithFolderAndLock(fileInfoId);
        if (found.isEmpty()) {
            return false;
        }
        return settleIfExpired(found.get(), now);
    }

    // ------------------------------------------------------------------ helpers

    private FileInfo lockLiveFile(int fileInfoId) {
        String folderPath = fileInfoRepository.lockAndReadFolderPath(fileInfoId)
                .orElseThrow(() -> new ResourceNotFoundException("file info not exists, id=" + fileInfoId));
        if (Bin.holds(folderPath)) {
            throw new ResourceNotFoundException("file info not exists (in the recycle bin), id=" + fileInfoId);
        }
        FileInfo file = ReadAfterLock.file(entityManager, fileInfoId, folderPath,
                () -> fileInfoRepository.findByIdWithFolderAndLock(fileInfoId)
                        .orElseThrow(() -> new ResourceNotFoundException("file info not exists, id=" + fileInfoId)));
        // Its folder held too: a folder being deleted has asked by now whether anything in it is checked out (issue 167).
        if (folderRepository.holdAndReadPath(file.getFolder().getId()).filter(path -> !Bin.holds(path)).isEmpty()) {
            throw new ResourceNotFoundException("file info not exists (in the recycle bin), id=" + fileInfoId);
        }
        return file;
    }

    private boolean isActivelyLocked(FileInfo file, Instant now) {
        return file.getCheckedOutBy() != null
                && (file.getCheckedOutExpiresAt() == null || file.getCheckedOutExpiresAt().isAfter(now));
    }

    /**
     * If the file carries an expired lock, clears it and records {@link FileEvent#FILE_LOCK_EXPIRED}.
     * Returns {@code true} if an expired lock was present and cleared.
     */
    private boolean settleIfExpired(FileInfo file, Instant now) {
        if (file.getCheckedOutBy() == null) {
            return false;
        }
        Instant expiresAt = file.getCheckedOutExpiresAt();
        if (expiresAt == null || expiresAt.isAfter(now)) {
            return false;
        }
        int previousHolderId = file.getCheckedOutBy().getId();
        String previousHolderName = file.getCheckedOutBy().getUsername();
        clearLockColumns(file);
        if (!Bin.holds(file.getFolder().getPath())) {
            fileHistoryService.record(FileEvent.FILE_LOCK_EXPIRED, file,
                    "expired at " + expiresAt + " (holder: " + previousHolderName + ")", previousHolderId);
        }
        logger.info("expired stale check-out lock on file id={} (holder={}, expiredAt={})",
                file.getId(), previousHolderName, expiresAt);
        return true;
    }

    private static void clearLockColumns(FileInfo file) {
        file.setCheckedOutBy(null);
        file.setCheckedOutAt(null);
        file.setCheckedOutExpiresAt(null);
        file.setLockToken(null);
        file.setLockReason(null);
    }

    private FileLockedException lockedByOther(FileInfo file) {
        String holder = file.getCheckedOutBy().getUsername();
        Instant expiresAt = file.getCheckedOutExpiresAt();
        return new FileLockedException(
                file.getId(), holder, expiresAt,
                "file id=" + file.getId() + " is checked out by " + holder
                        + (expiresAt != null ? " until " + expiresAt : ""),
                "file.locked.byOther",
                holder, expiresAt != null ? jalali.format(expiresAt) : "");
    }

    private FileLockDTO toDto(FileInfo file, int principalId, Instant now) {
        if (!isActivelyLocked(file, now)) {
            return FileLockDTO.unlocked();
        }
        User holder = file.getCheckedOutBy();
        String fullName = (holder.getFirstName() + " " + holder.getLastName()).trim();
        return new FileLockDTO(
                true,
                holder.getId(),
                holder.getUsername(),
                fullName.isEmpty() ? holder.getUsername() : fullName,
                file.getCheckedOutAt(),
                file.getCheckedOutExpiresAt(),
                file.getLockToken(),
                file.getLockReason(),
                holder.getId().equals(principalId));
    }

    private int resolveDurationHours(Integer requested) {
        if (requested == null) {
            return properties.defaultHours();
        }
        if (requested < 1 || requested > properties.maxHours()) {
            throw new InvalidDataException(
                    "lock duration must be between 1 and " + properties.maxHours() + " hours, got " + requested,
                    "file.lock.invalidDuration", properties.maxHours());
        }
        return requested;
    }

    private static String cleanReason(String reason) {
        if (reason == null) {
            return null;
        }
        String trimmed = reason.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= MAX_REASON_LENGTH ? trimmed : trimmed.substring(0, MAX_REASON_LENGTH);
    }

    private static String buildDetail(String head, String reason) {
        return reason == null || reason.isBlank() ? head : head + " — " + reason;
    }
}

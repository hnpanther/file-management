package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderClassLock;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.storage.BlobRemovalWorker;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.trash.Trash;
import com.hnp.filemanagement.trash.TrashEntryRepository;
import com.hnp.filemanagement.trash.TrashPurge;
import com.hnp.filemanagement.trash.TrashRestore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Concurrency tests for retention/legal-hold vs purge serialisation (issue 193) and consistent
 * lock ordering between {@code TrashPurge}/{@code TrashRestore} and {@code FolderService.move}
 * (issue 204).
 */
@SpringBootTest
@TestPropertySource(properties = "filemanagement.folder-access.enabled=false")
class RetentionPurgeConcurrencyTest extends DatabaseSupport {

    @Autowired
    private FileService fileService;
    @Autowired
    private FolderService folderService;
    @Autowired
    private Trash trash;
    @Autowired
    private TrashPurge trashPurge;
    @Autowired
    private TrashRestore trashRestore;
    @Autowired
    private TrashEntryRepository trashEntries;
    @Autowired
    private LegalHolds legalHolds;
    @Autowired
    private RetentionRules retentionRules;
    @Autowired
    private FolderClassLock folderClassLock;
    @Autowired
    private FileInfoRepository fileInfoRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private BlobRemovalWorker blobRemovalWorker;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;

    private int userId;
    private Folder topFolder;
    private Folder branchA;
    private Folder branchB;

    @BeforeEach
    void setUp() {
        User user = userRepository.save(TestData.user());
        userId = user.getId();
        FolderFixture.Chain chain = transactions.execute(status ->
                FolderFixture.chain(folderRepository, tagGroupRepository, user));
        topFolder = chain.category();
        branchA = folderRepository.findById(
                folderService.create(topFolder.getId(), "BranchA_" + TestData.nextSequence(), null, null, null, userId).id()
        ).orElseThrow();
        branchB = folderRepository.findById(
                folderService.create(topFolder.getId(), "BranchB_" + TestData.nextSequence(), null, null, null, userId).id()
        ).orElseThrow();
    }

    @AfterEach
    void tearDown() {
        blobRemovalWorker.processDue();
    }

    @Test
    @DisplayName("a purge waiting on a concurrent legal hold sees the committed hold and is refused")
    void purgeWaitsForConcurrentLegalHoldAndIsRefused() throws Exception {
        int workFolder = folderService.create(branchA.getId(), "Held_" + TestData.nextSequence(), null, null, null, userId).id();
        FileDetailsDTO uploaded = upload(workFolder, "evidence.txt");
        transactions.executeWithoutResult(status -> fileService.deleteCompleteFileById(uploaded.getFileInfoId(), userId));
        int entryId = trashEntries.findByFileInfoId(uploaded.getFileInfoId()).orElseThrow().getId();
        int holdId = legalHolds.place("Litigation " + TestData.nextSequence(), "Preserve", userId);

        // tx1 acquires FolderClassLock.exclusive() and places the hold on workFolder.
        // tx2 calls TrashPurge.purge(entryId) concurrently: must block on FolderClassLock.shared(),
        // then see the committed hold and refuse with DependencyResourceException.
        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch purgeStarted = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> holdTx = CompletableFuture.runAsync(() -> transactions.executeWithoutResult(status -> {
                folderClassLock.exclusive();
                lockHeld.countDown();
                await(purgeStarted);
                sleepQuietly(150);
                legalHolds.holdFolder(holdId, workFolder, userId);
            }), pool);

            CompletableFuture<Throwable> purgeTx = CompletableFuture.supplyAsync(() -> {
                await(lockHeld);
                purgeStarted.countDown();
                try {
                    trashPurge.purge(entryId, userId);
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            }, pool);

            holdTx.get(15, TimeUnit.SECONDS);
            Throwable result = purgeTx.get(15, TimeUnit.SECONDS);
            assertThat(result).isInstanceOf(DependencyResourceException.class);
            assertThat(fileInfoRepository.findById(uploaded.getFileInfoId())).isPresent();
            assertThat(trashEntries.findById(entryId)).isPresent();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("a nightly purgeExpired waiting on a concurrent retention rule keeps the entry")
    void nightlyPurgeWaitsForConcurrentRetentionRule() throws Exception {
        int workFolder = folderService.create(branchA.getId(), "Retained_" + TestData.nextSequence(), null, null, null, userId).id();
        FileDetailsDTO uploaded = upload(workFolder, "record.txt");
        transactions.executeWithoutResult(status -> fileService.deleteCompleteFileById(uploaded.getFileInfoId(), userId));
        int entryId = trashEntries.findByFileInfoId(uploaded.getFileInfoId()).orElseThrow().getId();
        jdbc.update("UPDATE trash_entry SET deleted_at = now() - interval '40 days' WHERE id = ?", entryId);

        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch purgeStarted = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> ruleTx = CompletableFuture.runAsync(() -> transactions.executeWithoutResult(status -> {
                folderClassLock.exclusive();
                lockHeld.countDown();
                await(purgeStarted);
                sleepQuietly(150);
                retentionRules.create(new RetentionRules.Draft("Keep 1 year " + TestData.nextSequence(),
                        workFolder, null, 1, RetentionRules.Unit.YEARS, "audit"), userId);
            }), pool);

            CompletableFuture<TrashPurge.Purged> purgeTx = CompletableFuture.supplyAsync(() -> {
                await(lockHeld);
                purgeStarted.countDown();
                return trashPurge.purgeExpired();
            }, pool);

            ruleTx.get(15, TimeUnit.SECONDS);
            purgeTx.get(15, TimeUnit.SECONDS);
            assertThat(trashEntries.findById(entryId)).isPresent();
            assertThat(fileInfoRepository.findById(uploaded.getFileInfoId())).isPresent();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("concurrent TrashPurge and TrashRestore against FolderService.move complete without deadlock (issue 204)")
    void purgeAndRestoreConcurrentWithFolderMoveNeverDeadlock() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            for (int round = 0; round < 6; round++) {
                int movingFolder = folderService.create(branchA.getId(), "Move_" + round + "_" + TestData.nextSequence(),
                        null, null, null, userId).id();
                FileDetailsDTO toPurge = upload(movingFolder, "purge_" + round + ".txt");
                FileDetailsDTO toRestore = upload(movingFolder, "restore_" + round + ".txt");
                int nestedBinned = folderService.create(movingFolder, "Sub_" + round + "_" + TestData.nextSequence(),
                        null, null, null, userId).id();

                transactions.executeWithoutResult(status -> {
                    fileService.deleteCompleteFileById(toPurge.getFileInfoId(), userId);
                    fileService.deleteCompleteFileById(toRestore.getFileInfoId(), userId);
                });
                int purgeEntry = trashEntries.findByFileInfoId(toPurge.getFileInfoId()).orElseThrow().getId();
                int restoreFileEntry = trashEntries.findByFileInfoId(toRestore.getFileInfoId()).orElseThrow().getId();
                int restoreFolderEntry = trash.deleteFolder(nestedBinned, userId, true, 100).getId();

                CountDownLatch ready = new CountDownLatch(3);
                CountDownLatch go = new CountDownLatch(1);
                List<CompletableFuture<Throwable>> futures = new ArrayList<>();

                futures.add(CompletableFuture.supplyAsync(() -> runAfter(ready, go,
                        () -> folderService.move(movingFolder, branchB.getId(), userId)), pool));
                futures.add(CompletableFuture.supplyAsync(() -> runAfter(ready, go,
                        () -> trashPurge.purge(purgeEntry, userId)), pool));
                int targetRestore = round % 2 == 0 ? restoreFileEntry : restoreFolderEntry;
                futures.add(CompletableFuture.supplyAsync(() -> runAfter(ready, go,
                        () -> trashRestore.restore(targetRestore, null, null, userId)), pool));

                assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
                go.countDown();
                for (CompletableFuture<Throwable> future : futures) {
                    Throwable error = future.get(20, TimeUnit.SECONDS);
                    // No PostgreSQL deadlock (40P01) or unexpected failure may occur.
                    if (error != null) {
                        assertThat(error)
                                .as("round %d unexpected error: %s", round, error)
                                .isInstanceOf(ResourceNotFoundException.class);
                    }
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private FileDetailsDTO upload(int folderId, String fileName) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription("desc " + fileName);
        request.setFileNameDescription(fileName);
        request.setFolderId(folderId);
        request.setMultipartFile(new MockMultipartFile("file", fileName, "text/plain",
                ("bytes of " + fileName).getBytes(StandardCharsets.UTF_8)));
        return transactions.execute(status -> fileService.createNewFile(request, userId, FileService.PRIVATE));
    }

    private static Throwable runAfter(CountDownLatch ready, CountDownLatch go, Runnable task) {
        ready.countDown();
        await(go);
        try {
            task.run();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting on latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

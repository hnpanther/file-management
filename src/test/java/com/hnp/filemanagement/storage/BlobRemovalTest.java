package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.monitoring.CheckResult;
import com.hnp.filemanagement.monitoring.Problem;
import com.hnp.filemanagement.monitoring.check.RemovalCheck;
import com.hnp.filemanagement.report.ReportFormat;
import com.hnp.filemanagement.shared.config.FileManagementProperties;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.exception.StorageUnavailableException;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.trash.TrashEntryRepository;
import com.hnp.filemanagement.trash.TrashPurge;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * End-to-end and unit tests for durable deferred blob removal ({@code storage_removal},
 * {@link BlobRemovals}, {@link BlobRemovalWorker}, and {@link RemovalCheck}; issues 189 and 190).
 */
@SpringBootTest
class BlobRemovalTest extends DatabaseSupport {

    @Autowired
    private FileService fileService;
    @Autowired
    private TrashPurge trashPurge;
    @Autowired
    private TrashEntryRepository trashEntries;
    @Autowired
    private FileDetailsRepository fileDetailsRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private BlobStore blobStore;
    @Autowired
    private BlobRemovals blobRemovals;
    @Autowired
    private BlobRemovalWorker blobRemovalWorker;
    @Autowired
    private RemovalCheck removalCheck;
    @Autowired
    private FileManagementProperties properties;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private JalaliDate jalali;
    @Autowired
    private ReportFormat format;
    @Autowired
    private UiMessages messages;

    private int userId;
    private int folderId;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM storage_removal");
        User user = userRepository.save(TestData.user());
        userId = user.getId();
        folderId = transactions.execute(status -> FolderFixture.chain(folderRepository, tagGroupRepository,
                userRepository.findById(userId).orElseThrow()).tagId());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM storage_removal");
    }

    @Test
    @DisplayName("committed purge enqueues a removal row, rolled-back purge enqueues nothing, and delayed due_at protects bytes during the backup window")
    void commitDelayAndRollback() {
        FileDetailsDTO rolledBack = upload("rollback.txt");
        StorageKey rolledBackKey = keyOf(rolledBack.getId());
        transactions.executeWithoutResult(status -> fileService.deleteCompleteFileById(rolledBack.getFileInfoId(), userId));
        int rolledBackEntry = trashEntries.findByFileInfoId(rolledBack.getFileInfoId()).orElseThrow().getId();

        transactions.executeWithoutResult(status -> {
            trashPurge.purge(rolledBackEntry, userId);
            status.setRollbackOnly();
        });
        assertThat(blobRemovals.countWaiting()).isZero();
        assertThat(blobStore.exists(rolledBackKey)).isTrue();

        // Now purge a second file and simulate a 24h backup window by pushing due_at into the future.
        FileDetailsDTO purged = upload("delayed.txt");
        StorageKey purgedKey = keyOf(purged.getId());
        FileDetailsDTO unrelated = upload("unrelated.txt");
        StorageKey unrelatedKey = keyOf(unrelated.getId());

        transactions.executeWithoutResult(status -> fileService.deleteCompleteFileById(purged.getFileInfoId(), userId));
        int purgedEntry = trashEntries.findByFileInfoId(purged.getFileInfoId()).orElseThrow().getId();
        trashPurge.purge(purgedEntry, userId);

        assertThat(blobRemovals.countWaiting()).isEqualTo(1);
        jdbc.update("UPDATE storage_removal SET due_at = now() + interval '24 hours'");

        // Within the 24h backup window: worker leaves bytes intact, RemovalCheck is OK.
        assertThat(blobRemovalWorker.processDue()).isZero();
        assertThat(blobStore.exists(purgedKey)).isTrue();
        assertThat(removalCheck.look(Instant.now()).problems()).isEmpty();

        // Once due_at arrives: worker deletes the purged directory and leaves unrelated keys untouched.
        jdbc.update("UPDATE storage_removal SET due_at = now() - interval '1 minute'");
        assertThat(blobRemovalWorker.processDue()).isEqualTo(1);
        assertThat(blobRemovals.countWaiting()).isZero();
        assertThat(blobStore.exists(purgedKey)).isFalse();
        assertThat(blobStore.exists(unrelatedKey)).isTrue();
    }

    @Test
    @DisplayName("store outage stops the round immediately and succeeds on retry; non-outage error records backoff; missing bytes complete idempotently")
    void outageBackoffAndIdempotency() {
        FileDetailsDTO first = upload("outage-1.txt");
        FileDetailsDTO second = upload("outage-2.txt");
        transactions.executeWithoutResult(status -> {
            fileService.deleteCompleteFileById(first.getFileInfoId(), userId);
            fileService.deleteCompleteFileById(second.getFileInfoId(), userId);
        });
        trashPurge.purge(trashEntries.findByFileInfoId(first.getFileInfoId()).orElseThrow().getId(), userId);
        trashPurge.purge(trashEntries.findByFileInfoId(second.getFileInfoId()).orElseThrow().getId(), userId);
        assertThat(blobRemovals.countWaiting()).isEqualTo(2);

        // 1. StorageUnavailableException: stops on first entry, leaves both untouched, attempts stay 0.
        BlobStore unavailable = mock(BlobStore.class);
        doThrow(new StorageUnavailableException("s3 down")).when(unavailable).deleteDirectory(anyString());
        Instant now = Instant.now();
        BlobRemovalWorker outageWorker = new BlobRemovalWorker(blobRemovals, unavailable, properties,
                Clock.fixed(now, ZoneOffset.UTC));
        assertThat(outageWorker.processDue()).isZero();
        assertThat(blobRemovals.countWaiting()).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT attempts FROM storage_removal", Integer.class)).containsExactly(0, 0);

        // 2. Non-outage RuntimeException on first row -> attempts=1, last_error recorded, due_at pushed by 1m;
        //    second row throws ResourceNotFoundException (already gone) -> completes idempotently!
        AtomicInteger call = new AtomicInteger();
        BlobStore flaky = mock(BlobStore.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            if (call.getAndIncrement() == 0) {
                throw new IllegalStateException("disk permission error");
            }
            throw new ResourceNotFoundException("already gone");
        }).when(flaky).deleteDirectory(anyString());
        BlobRemovalWorker flakyWorker = new BlobRemovalWorker(blobRemovals, flaky, properties,
                Clock.fixed(now, ZoneOffset.UTC));
        assertThat(flakyWorker.processDue()).isEqualTo(1);
        assertThat(blobRemovals.countWaiting()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT attempts FROM storage_removal", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT last_error FROM storage_removal", String.class)).isEqualTo("IllegalStateException");
        Timestamp pushedDue = jdbc.queryForObject("SELECT due_at FROM storage_removal", Timestamp.class);
        assertThat(pushedDue.toInstant()).isAfter(now.plusSeconds(30));

        // 3. Once backoff elapses and store recovers, the remaining row completes cleanly.
        BlobRemovalWorker recovered = new BlobRemovalWorker(blobRemovals, blobStore, properties,
                Clock.fixed(now.plus(Duration.ofMinutes(2)), ZoneOffset.UTC));
        assertThat(recovered.processDue()).isEqualTo(1);
        assertThat(blobRemovals.countWaiting()).isZero();
    }

    @Test
    @DisplayName("a removal row still referenced by a live database row is never deleted from storage")
    void liveReferenceProtectsBytes() {
        FileDetailsDTO live = upload("still-live.txt");
        StorageKey liveKey = keyOf(live.getId());
        String dir = StorageLayout.directoryFor(live.getFileInfoId());

        transactions.executeWithoutResult(status -> {
            blobRemovals.enqueueDirectory(dir, live.getFileInfoId(), 999999);
            blobRemovals.enqueueObject(liveKey.value(), live.getFileInfoId(), live.getId(), 999999);
        });

        BlobStore spyStore = mock(BlobStore.class);
        BlobRemovalWorker worker = new BlobRemovalWorker(blobRemovals, spyStore, properties, Clock.systemUTC());
        assertThat(worker.processDue()).isZero();
        verify(spyStore, never()).deleteDirectory(anyString());
        verify(spyStore, never()).delete(any());
        assertThat(blobRemovals.countWaiting()).isEqualTo(2);
        assertThat(blobStore.exists(liveKey)).isTrue();
    }

    @Test
    @DisplayName("RemovalCheck warns when any queued removal is more than 24 hours past its due_at")
    void removalCheckWarnsOnOverdue() {
        Instant now = Instant.parse("2027-01-01T12:00:00Z");
        transactions.executeWithoutResult(status ->
                blobRemovals.enqueueDirectory("files/s000/999999", 999999, 1));
        jdbc.update("UPDATE storage_removal SET due_at = ?", Timestamp.from(now.minus(Duration.ofHours(2))));

        RemovalCheck check = new RemovalCheck(blobRemovals, jalali, format, messages);
        CheckResult ok = check.look(now);
        assertThat(ok.problems()).isEmpty();
        assertThat(ok.measures()).singleElement().satisfies(m -> {
            assertThat(m.name()).isEqualTo("storage.removal.pending");
            assertThat(m.value()).isEqualTo(1);
        });

        jdbc.update("UPDATE storage_removal SET due_at = ?", Timestamp.from(now.minus(Duration.ofHours(25))));
        CheckResult overdue = check.look(now);
        assertThat(overdue.problems()).extracting(Problem::part).containsExactly("overdue");
    }

    private StorageKey keyOf(int fileDetailsId) {
        return StorageKey.of(fileDetailsRepository.findById(fileDetailsId).orElseThrow().getStorageKey());
    }

    private FileDetailsDTO upload(String fileName) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription("desc " + fileName);
        request.setFileNameDescription(fileName);
        request.setFolderId(folderId);
        request.setMultipartFile(new MockMultipartFile("file", fileName, "text/plain",
                ("bytes of " + fileName).getBytes(StandardCharsets.UTF_8)));
        return transactions.execute(status -> fileService.createNewFile(request, userId, FileService.PRIVATE));
    }
}

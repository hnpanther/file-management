package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.shared.config.FileManagementProperties;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.MutableClock;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What is left over when a request dies between writing bytes and committing the row that names
 * them (roadmap 2.3, {@code docs/issues.md} issue 3).
 *
 * <p>{@link StorageWriterTest} covers every failure the application lives to see. This covers the
 * one it does not: a note in {@code file_storage_write} with nobody left to clear it. The clock is
 * moved by hand, because a note is only settled once it is older than any request could be.
 */
@ServiceIntegrationTest
@Import(MutableClock.Config.class)
@TestPropertySource(properties = {
        "filemanagement.storage.unfinished-after-minutes=30",
        "filemanagement.storage.sweep-batch-size=2"})
class StorageSweeperTest extends DatabaseSupport {

    @Autowired
    private StorageSweeper underTest;
    @Autowired
    private StorageWriter writer;
    @Autowired
    private BlobStore blobStore;
    @Autowired
    private FileStorageWriteRepository journal;
    @Autowired
    private FileDetailsRepository fileDetailsRepository;
    @Autowired
    private FileService fileService;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private MutableClock clock;
    @Autowired
    private com.hnp.filemanagement.shared.config.FileManagementProperties properties;
    @Value("${filemanagement.base-dir}")
    private String baseDir;

    private int adminId;
    private FolderFixture.Chain chain;

    @BeforeEach
    void setUp() {
        // Clear any leftover write-journal notes from non-transactional tests in the same JVM (issue 165).
        journal.deleteAll();
        journal.flush();
        Role adminRole = roleRepository.save(TestData.role("ADMIN"));
        User admin = TestData.user();
        admin.getRoles().add(adminRole);
        adminId = userRepository.save(admin).getId();
        chain = FolderFixture.chain(folderRepository, tagGroupRepository, admin);
    }

    @Test
    @DisplayName("bytes no revision claims are removed, once the write is old enough to be abandoned")
    void removesOrphanedBytes() {
        String key = orphan("lost.txt");
        noteFrom(key, Instant.now(clock).minus(Duration.ofMinutes(31)));

        assertThat(underTest.sweep()).isEqualTo(1);

        assertThat(blobStore.exists(StorageKey.of(key))).as("nothing could ever have read them").isFalse();
        assertThat(journal.count()).as("and the note is settled").isZero();
    }

    @Test
    @DisplayName("bytes a revision does claim are left alone: the transaction committed after all")
    void keepsTheBytesOfACommittedRevision() {
        FileDetailsDTO uploaded = upload("kept.txt");
        // Another key than the upload's own, which is under way until this test's transaction ends.
        String key = orphan("kept.txt");
        fileDetailsRepository.findById(uploaded.getId()).orElseThrow().setStorageKey(key);
        fileDetailsRepository.flush();
        FileStorageWrite stale = noteFrom(key, Instant.now(clock).minus(Duration.ofMinutes(31)));

        assertThat(underTest.sweep()).as("nothing removed").isZero();

        assertThat(blobStore.exists(StorageKey.of(key))).isTrue();
        // That note, and not a count: the upload above left its own note, committed in a transaction
        // of its own and still in flight while this test's transaction is open. Under MySQL's
        // REPEATABLE READ this transaction's snapshot hid it and a count of zero passed by accident;
        // under PostgreSQL's READ COMMITTED it is there, as it is in production.
        assertThat(journal.existsById(stale.getId())).as("only the stale note is settled").isFalse();
    }

    @Test
    @DisplayName("a write that is merely slow is not touched")
    void leavesAWriteInFlightAlone() {
        String key = orphan("in-flight.txt");
        noteFrom(key, Instant.now(clock).minus(Duration.ofMinutes(29)));

        assertThat(underTest.sweep()).isZero();

        assertThat(blobStore.exists(StorageKey.of(key))).as("it may still be being written").isTrue();
        assertThat(journal.count()).isEqualTo(1);

        // And it is settled as soon as it is old enough: the timeout is a delay, not an exemption.
        clock.advance(Duration.ofMinutes(2));
        assertThat(underTest.sweep()).isEqualTo(1);
        assertThat(blobStore.exists(StorageKey.of(key))).isFalse();
    }

    @Test
    @DisplayName("a write whose transaction is still open is left alone, however old its note - and does not hide the others (issue 164)")
    void leavesAWriteUnderWay() {
        String slow = "files/s000/998/slow/v1/slow.txt";
        writer.write(slow, new ByteArrayInputStream(new byte[]{1}));
        for (int i = 0; i < 3; i++) {
            noteFrom(orphan("beside-" + i + ".txt"), Instant.now(clock).plusSeconds(1));
        }
        clock.advance(Duration.ofHours(5));

        assertThat(underTest.sweep()).isEqualTo(3);

        assertThat(blobStore.exists(StorageKey.of(slow))).as("its transaction may still commit").isTrue();
        assertThat(journal.findAll()).extracting(FileStorageWrite::getStorageKey).containsExactly(slow);
    }

    @Test
    @DisplayName("a store that does not answer ends the sweep and keeps the note; after a week it is given up")
    void keepsTheNoteWhileTheStoreIsAway() {
        String key = orphan("away.txt");
        noteFrom(key, Instant.now(clock).minus(Duration.ofMinutes(31)));
        BlobStore away = org.mockito.Mockito.mock(BlobStore.class);
        org.mockito.Mockito.when(away.exists(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new com.hnp.filemanagement.shared.exception.StorageUnavailableException("no answer"));
        StorageSweeper sweeper = new StorageSweeper(journal, fileDetailsRepository, away, properties, clock, writer);

        assertThat(sweeper.sweep()).isZero();
        assertThat(journal.count()).isEqualTo(1);

        clock.advance(Duration.ofDays(8));
        assertThat(sweeper.sweep()).isZero();
        assertThat(journal.count()).isZero();
    }

    @Test
    @DisplayName("a note whose bytes were never written is settled without complaint")
    void settlesANoteWithNoBytes() {
        noteFrom("files/s000/999999/never/v1/never.txt", Instant.now(clock).minus(Duration.ofMinutes(31)));

        assertThat(underTest.sweep()).as("there was nothing to remove").isZero();
        assertThat(journal.count()).isZero();
    }

    @Test
    @DisplayName("more notes than fit in one batch are all settled")
    void settlesMoreThanOneBatch() {
        // The batch size is two; five notes make three reads, and the last one is short.
        for (int i = 0; i < 5; i++) {
            noteFrom(orphan("lost-" + i + ".txt"), Instant.now(clock).minus(Duration.ofMinutes(31 + i)));
        }

        assertThat(underTest.sweep()).isEqualTo(5);
        assertThat(journal.count()).isZero();
    }

    @Test
    @DisplayName("the scheduled run does nothing where the sweep is switched off")
    void theScheduleCanBeSwitchedOff() {
        String key = orphan("lost.txt");
        noteFrom(key, Instant.now(clock).minus(Duration.ofMinutes(31)));

        StorageSweeper switchedOff = new StorageSweeper(journal, fileDetailsRepository, blobStore,
                sweepDisabled(), clock, writer);
        switchedOff.scheduledSweep();

        assertThat(blobStore.exists(StorageKey.of(key))).isTrue();
        assertThat(journal.count()).as("left for an operator to run by hand").isEqualTo(1);
    }

    // ---------------------------------------------------------------- fixture

    /** Bytes on disk that no row names - what a killed request leaves behind. */
    private String orphan(String fileName) {
        String name = fileName.substring(0, fileName.indexOf('.'));
        String key = "files/s000/999/" + name + "/v1/" + fileName;
        blobStore.put(StorageKey.of(key), new ByteArrayInputStream(fileName.getBytes(StandardCharsets.UTF_8)));
        return key;
    }

    private FileStorageWrite noteFrom(String storageKey, Instant startedAt) {
        FileStorageWrite note = new FileStorageWrite();
        note.setStorageKey(storageKey);
        note.setCreatedAt(startedAt);
        return journal.save(note);
    }

    private FileDetailsDTO upload(String fileName) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription("description of " + fileName);
        request.setFileNameDescription(fileName);
        request.setFolderId(chain.tagId());
        request.setMultipartFile(new MockMultipartFile(fileName, fileName, "text/plain", TestData.bytesFor(fileName)));
        return fileService.createNewFile(request, adminId, 0);
    }

    private FileManagementProperties sweepDisabled() {
        return new FileManagementProperties(baseDir, null, null, null, null, null,
                new FileManagementProperties.Storage(null, null, false, null, null, null, false, null, null, false), null, null, null, null, null);
    }
}

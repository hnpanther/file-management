package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderClassAssignment;
import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.QuotaExceededException;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Concurrency tests for issue 191: a folder moved, reclassified to a container, or placed under a
 * tighter quota while an upload is streaming bytes into storage is re-read after acquiring
 * {@code FOR SHARE} on the folder row so quota, container rules, access, and mirrored tags reflect
 * the committed destination.
 */
@SpringBootTest
@TestPropertySource(properties = "filemanagement.folder-access.enabled=false")
class UploadMoveConcurrencyTest extends DatabaseSupport {

    @Autowired
    private FileService fileService;
    @Autowired
    private FolderService folderService;
    @Autowired
    private FolderClassService folderClassService;
    @Autowired
    private FolderClassAssignment folderClassAssignment;
    @Autowired
    private FileInfoRepository fileInfoRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;

    private int userId;
    private Folder topA;
    private Folder topB;

    @BeforeEach
    void setUp() {
        User user = userRepository.save(TestData.user());
        userId = user.getId();
        topA = transactions.execute(status -> FolderFixture.chain(folderRepository, tagGroupRepository, user).category());
        topB = transactions.execute(status -> FolderFixture.chain(folderRepository, tagGroupRepository, user).category());
    }

    @Test
    @DisplayName("a folder moved under a tight quota while an upload is streaming refuses the upload cleanly with no orphan bytes")
    void folderMovedUnderTightQuotaMidUploadRefusesUpload() throws Exception {
        int sourceFolder = folderService.create(topA.getId(), "Moving_" + TestData.nextSequence(), null, null, null, userId).id();
        int tightQuotaParent = folderService.create(topB.getId(), "Tight_" + TestData.nextSequence(), null, null, null, userId).id();
        jdbc.update("UPDATE folder SET quota_bytes = ? WHERE id = ?", 100L, tightQuotaParent);

        byte[] payload = "a".repeat(512).getBytes();
        String name = "quota_race_" + TestData.nextSequence();
        long writesBefore = count("SELECT count(*) FROM file_storage_write");

        Throwable error = runUploadPausedMidStream(sourceFolder, name + ".txt", payload,
                () -> folderService.move(sourceFolder, tightQuotaParent, userId));

        assertThat(error).isInstanceOf(QuotaExceededException.class);
        assertThat(count("SELECT count(*) FROM file_info WHERE file_name = '" + name + "'")).isZero();
        assertThat(count("SELECT count(*) FROM file_storage_write")).isEqualTo(writesBefore);
    }

    @Test
    @DisplayName("a folder moved to another branch mid-upload re-derives the new file's mirrored tags to match its destination")
    void folderMovedToNewBranchMidUploadRetagsFile() throws Exception {
        int sourceFolder = folderService.create(topA.getId(), "Relocated_" + TestData.nextSequence(), null, null, null, userId).id();
        int targetBranch = folderService.create(topB.getId(), "Dest_" + TestData.nextSequence(), null, null, null, userId).id();

        byte[] payload = "moved mid-upload".getBytes();
        String name = "retag_race_" + TestData.nextSequence();

        Throwable error = runUploadPausedMidStream(sourceFolder, name + ".txt", payload,
                () -> folderService.move(sourceFolder, targetBranch, userId));

        assertThat(error).isNull();
        Integer fileId = jdbc.queryForObject("SELECT id FROM file_info WHERE file_name = ?", Integer.class, name);
        assertThat(fileId).isNotNull();
        List<String> tagNames = jdbc.queryForList("""
                SELECT t.name FROM file_tag ft JOIN tag t ON t.id = ft.tag_id WHERE ft.file_info_id = ?
                """, String.class, fileId);
        assertThat(tagNames).contains(topB.getName()).doesNotContain(topA.getName());
        assertThat(fileInfoRepository.findIdsWhoseTagsDisagreeWithTheFolders()).doesNotContain(fileId);
    }

    @Test
    @DisplayName("a folder changed to a container class mid-upload refuses the upload with upload.invalid.folderIsContainer")
    void folderReclassifiedToContainerMidUploadRefusesUpload() throws Exception {
        int targetFolder = folderService.create(topA.getId(), "BecomesContainer_" + TestData.nextSequence(),
                null, null, null, userId).id();
        int containerClassId = folderClassService.create(
                new FolderClassService.Definition("Container_" + TestData.nextSequence(), "کلاس ظرف",
                        true, "NONE", null, List.of()), userId);

        byte[] payload = "should be rejected".getBytes();
        String name = "container_race_" + TestData.nextSequence();
        long writesBefore = count("SELECT count(*) FROM file_storage_write");

        Throwable error = runUploadPausedMidStream(targetFolder, name + ".txt", payload,
                () -> folderClassAssignment.set(targetFolder, containerClassId, userId));

        assertThat(error).isInstanceOf(InvalidDataException.class);
        assertThat(((InvalidDataException) error).getMessageCode()).contains("upload.invalid.folderIsContainer");
        assertThat(count("SELECT count(*) FROM file_info WHERE file_name = '" + name + "'")).isZero();
        assertThat(count("SELECT count(*) FROM file_storage_write")).isEqualTo(writesBefore);
    }

    @Test
    @DisplayName("an ancestor quota lowered below the upload size mid-upload refuses the upload after refreshing the quota")
    void ancestorQuotaLoweredMidUploadRefusesUpload() throws Exception {
        int parent = folderService.create(topA.getId(), "QuotaParent_" + TestData.nextSequence(), null, null, null, userId).id();
        jdbc.update("UPDATE folder SET quota_bytes = ? WHERE id = ?", 10_000L, parent);
        int child = folderService.create(parent, "Child_" + TestData.nextSequence(), null, null, null, userId).id();

        byte[] payload = "b".repeat(1024).getBytes();
        String name = "lowered_quota_" + TestData.nextSequence();

        Throwable error = runUploadPausedMidStream(child, name + ".txt", payload,
                () -> jdbc.update("UPDATE folder SET quota_bytes = ? WHERE id = ?", 256L, parent));

        assertThat(error).isInstanceOf(QuotaExceededException.class);
        assertThat(count("SELECT count(*) FROM file_info WHERE file_name = '" + name + "'")).isZero();
    }

    /**
     * Runs {@code createNewFile} using a {@link MockMultipartFile} whose {@code getInputStream()} pauses
     * while {@code StorageWriter.write(...)} is reading bytes, executes {@code concurrentMutation} on a
     * second thread, then lets the upload stream finish.
     */
    private Throwable runUploadPausedMidStream(int folderId, String fileName, byte[] content,
                                               Runnable concurrentMutation) throws Exception {
        CountDownLatch inStorageWrite = new CountDownLatch(1);
        CountDownLatch mutationDone = new CountDownLatch(1);
        MockMultipartFile pausingFile = new MockMultipartFile("file", fileName, "application/octet-stream", content) {
            private int streamCalls = 0;

            @Override
            public InputStream getInputStream() throws IOException {
                int call = ++streamCalls;
                // First calls are ContentTypes.detect (before insert & in newFileDetails); the last
                // call is StorageWriter.write(...) inside FileService.store(...).
                if (call >= 3) {
                    inStorageWrite.countDown();
                    try {
                        if (!mutationDone.await(15, TimeUnit.SECONDS)) {
                            throw new IOException("timed out waiting for concurrent mutation");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                }
                return new ByteArrayInputStream(content);
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Throwable> upload = CompletableFuture.supplyAsync(() -> {
                try {
                    FileInfoDTO request = new FileInfoDTO();
                    request.setDescription("race upload");
                    request.setFileNameDescription(fileName);
                    request.setFolderId(folderId);
                    request.setMultipartFile(pausingFile);
                    fileService.createNewFile(request, userId, FileService.PRIVATE);
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            }, pool);

            assertThat(inStorageWrite.await(10, TimeUnit.SECONDS)).isTrue();
            try {
                concurrentMutation.run();
            } finally {
                mutationDone.countDown();
            }
            return upload.get(20, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0L : value;
    }
}

package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.UserHomeService;
import com.hnp.filemanagement.folder.domain.QuotaExceededException;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.storage.BlobStore;
import com.hnp.filemanagement.storage.StorageKey;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.trash.Trash;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two changes at once (issues 163, 167), in real transactions: a change to a file holds the file's row before it reads
 * it, so it comes wholly before or wholly after another - a deleted file is not brought back by a description saved
 * at that moment, nor a check-out wiped - and a file is not left behind in a folder that went to the recycle bin.
 */
@SpringBootTest
class FileChangeConcurrencyTest extends DatabaseSupport {

    @Autowired
    private FileService fileService;
    @Autowired
    private FileLockService fileLockService;
    @Autowired
    private ObjectStoreService objects;
    @Autowired
    private FileInfoRepository files;
    @Autowired
    private FolderService folderService;
    @Autowired
    private UserHomeService homes;
    @Autowired
    private Trash trash;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private BlobStore blobStore;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;

    private int userId;
    private int otherId;
    private Folder folder;

    @BeforeEach
    void setUp() {
        transactions.executeWithoutResult(status -> {
            User writer = userRepository.save(TestData.user());
            userId = writer.getId();
            otherId = userRepository.save(TestData.user()).getId();
            folder = FolderFixture.chain(folderRepository, tagGroupRepository, writer).tag();
        });
    }

    @Test
    @DisplayName("a description saved while the file is being deleted waits, and finds it gone: the file stays in the bin")
    void aChangeDuringADelete() throws Exception {
        int id = newFile(folder.getId(), "gone" + TestData.nextSequence());
        Throwable refused = during(() -> fileService.deleteCompleteFileById(id, userId),
                () -> fileService.updateFileInfoDescription(id, "too late", userId));
        assertThat(refused).isInstanceOf(ResourceNotFoundException.class);
        assertThat(folderPathOf(id)).startsWith("/0/");
        assertThat(jdbc.queryForObject("SELECT description FROM file_info WHERE id = ?", String.class, id)).isNotEqualTo("too late");
    }

    @Test
    @DisplayName("the same with the file read before the delete committed: what the transaction read earlier is not written back")
    void aStaleReadDoesNotBringTheFileBack() {
        int id = newFile(folder.getId(), "stale" + TestData.nextSequence());
        Throwable refused = failureOf(() -> transactions.executeWithoutResult(status -> {
            files.findById(id).orElseThrow();
            inAnotherTransaction(() -> fileService.deleteCompleteFileById(id, userId));
            fileService.updateFileInfoDescription(id, "stale", userId);
        }));
        assertThat(refused).isInstanceOf(ResourceNotFoundException.class);
        assertThat(folderPathOf(id)).startsWith("/0/");
    }

    @Test
    @DisplayName("a check-out made after the file was read is not wiped by the change that read it")
    void aCheckOutSurvives() {
        int id = newFile(folder.getId(), "held" + TestData.nextSequence());
        transactions.executeWithoutResult(status -> {
            files.findById(id).orElseThrow();
            inAnotherTransaction(() -> fileLockService.checkOut(id, 2, "editing", userId));
            fileService.updateFileInfoDescription(id, "changed", userId);
        });
        assertThat(jdbc.queryForObject("SELECT checked_out_by FROM file_info WHERE id = ?", Integer.class, id)).isEqualTo(userId);
        assertThat(jdbc.queryForObject("SELECT description FROM file_info WHERE id = ?", String.class, id)).isEqualTo("changed");
    }

    @Test
    @DisplayName("a change while another person checks the file out waits, and is refused by the lock it then sees")
    void aChangeDuringACheckOut() throws Exception {
        int id = newFile(folder.getId(), "locked" + TestData.nextSequence());
        Throwable refused = during(() -> fileLockService.checkOut(id, 2, "editing", otherId),
                () -> fileService.updateFileInfoDescription(id, "ignored the lock", userId));
        assertThat(refused).isInstanceOf(FileLockedException.class);
    }

    @Test
    @DisplayName("a change while the file is moved waits and is made where the file now is - it is not lost to a 404")
    void aChangeDuringAMove() throws Exception {
        int id = newFile(folder.getId(), "moved" + TestData.nextSequence());
        int target = folderService.create(folder.getId(), "Target" + TestData.nextSequence(), null, null, null, userId).id();
        Throwable refused = during(() -> fileService.moveFile(id, target, userId),
                () -> fileService.updateFileInfoDescription(id, "after the move", userId));
        assertThat(refused).isNull();
        assertThat(jdbc.queryForObject("SELECT folder_id FROM file_info WHERE id = ?", Integer.class, id)).isEqualTo(target);
        assertThat(jdbc.queryForObject("SELECT description FROM file_info WHERE id = ?", String.class, id)).isEqualTo("after the move");
    }

    @Test
    @DisplayName("a file uploaded while its folder is deleted is refused, and leaves no row and no bytes")
    void anUploadIntoAFolderBeingDeleted() throws Exception {
        int doomed = folderService.create(folder.getId(), "Doomed" + TestData.nextSequence(), null, null, null, userId).id();
        String name = "late" + TestData.nextSequence();
        long notes = count("SELECT count(*) FROM file_storage_write");
        Throwable refused = during(() -> trash.deleteFolder(doomed, userId, true, 100), () -> newFile(doomed, name));
        assertThat(refused).isInstanceOf(ResourceNotFoundException.class);
        assertThat(count("SELECT count(*) FROM file_info WHERE file_name = '" + name + "'")).isZero();
        assertThat(count("SELECT count(*) FROM file_storage_write")).as("the write is settled").isEqualTo(notes);
    }

    @Test
    @DisplayName("a folder deleted while a file is uploaded into it waits for the upload, and takes the file with it")
    void aFolderDeletedDuringAnUpload() throws Exception {
        int doomed = folderService.create(folder.getId(), "Doomed" + TestData.nextSequence(), null, null, null, userId).id();
        String name = "early" + TestData.nextSequence();
        Throwable refused = during(() -> newFile(doomed, name), () -> trash.deleteFolder(doomed, userId, true, 100));
        assertThat(refused).isNull();
        Integer id = jdbc.queryForObject("SELECT id FROM file_info WHERE file_name = ?", Integer.class, name);
        assertThat(folderPathOf(id)).startsWith("/0/");
        assertThat(blobStore.exists(StorageKey.of(jdbc.queryForObject(
                "SELECT storage_key FROM file_details WHERE file_info_id = ?", String.class, id)))).as("kept, as the bin keeps").isTrue();
    }

    @Test
    @DisplayName("a file moved into a folder being deleted is refused, and stays where it was")
    void aMoveIntoAFolderBeingDeleted() throws Exception {
        int doomed = folderService.create(folder.getId(), "Doomed" + TestData.nextSequence(), null, null, null, userId).id();
        int id = newFile(folder.getId(), "stays" + TestData.nextSequence());
        Throwable refused = during(() -> trash.deleteFolder(doomed, userId, true, 100),
                () -> fileService.moveFile(id, doomed, userId));
        assertThat(refused).isInstanceOf(ResourceNotFoundException.class);
        assertThat(jdbc.queryForObject("SELECT folder_id FROM file_info WHERE id = ?", Integer.class, id)).isEqualTo(folder.getId());
    }

    @Test
    @DisplayName("a folder made in a home while its user is renamed gets the new key, and the files the new tags")
    void aHomeRenamed() throws Exception {
        Folder home = homes.ensureHome(userId, userId);
        int id = newFile(home.getId(), "tagged" + TestData.nextSequence());
        String renamed = "renamed" + TestData.nextSequence();
        String inside = "Inside" + TestData.nextSequence();
        Throwable refused = during(() -> homes.renameHomeOf(userId, renamed, userId),
                () -> folderService.create(home.getId(), inside, null, null, null, userId));
        assertThat(refused).isNull();
        assertThat(jdbc.queryForObject("SELECT key_path FROM folder WHERE name = ?", String.class, inside))
                .isEqualTo(renamed + "/" + inside + "/");
        assertThat(jdbc.queryForList("SELECT t.name FROM file_tag ft JOIN tag t ON t.id = ft.tag_id WHERE ft.file_info_id = ?",
                String.class, id)).contains(renamed).doesNotContain(home.getName());
        assertThat(folderRepository.findRowsWhoseKeyPathDisagrees()).isEmpty();
    }

    @Test
    @DisplayName("the same for any folder renamed; a new label alone waits for nobody")
    void aFolderRenamed() throws Exception {
        int top = folderService.create(folder.getId(), "Old" + TestData.nextSequence(), null, null, null, userId).id();
        String renamed = "New" + TestData.nextSequence();
        String inside = "In" + TestData.nextSequence();
        Throwable refused = during(() -> folderService.rename(top, renamed, "New", null, userId),
                () -> folderService.create(top, inside, null, null, null, userId));
        assertThat(refused).isNull();
        assertThat(jdbc.queryForObject("SELECT key_path FROM folder WHERE name = ?", String.class, inside))
                .endsWith("/" + renamed + "/" + inside + "/");

        transactions.executeWithoutResult(status -> {
            folderService.create(folder.getId(), "Open" + TestData.nextSequence(), null, null, null, userId);
            // On another connection while this one holds the lock shared: a rename would wait for it, a label does not.
            inAnotherTransaction(() -> folderService.rename(top, renamed, "A label", null, userId));
        });
    }

    @Test
    @DisplayName("v2 finds the file by its key before it stores: a check-out made at that moment is seen, and refuses it")
    void aPutByKeyDuringACheckOut() throws Exception {
        String name = "putlock" + TestData.nextSequence();
        int id = newFile(folder.getId(), name);
        assertThat(during(() -> fileLockService.checkOut(id, 2, "editing", otherId), () -> putByKey(name)))
                .isInstanceOf(FileLockedException.class);
        assertThat(revisionsOf(id)).isEqualTo(1);
    }

    @Test
    @DisplayName("two PUTs of one key are two versions, one after the other")
    void twoPutsOfOneKey() throws Exception {
        String name = "twice" + TestData.nextSequence();
        int id = newFile(folder.getId(), name);
        assertThat(during(() -> putByKey(name), () -> putByKey(name))).isNull();
        assertThat(jdbc.queryForList("SELECT version FROM file_details WHERE file_info_id = ? ORDER BY version", Integer.class, id))
                .containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("two first uploads of one name: the second is refused as a duplicate, not by an index - spelled alike or folded alike")
    void twoFirstUploads() throws Exception {
        String name = "first" + TestData.nextSequence();
        assertThat(during(() -> newFile(folder.getId(), name), () -> newFile(folder.getId(), name.toUpperCase())))
                .isInstanceOf(DuplicateResourceException.class);
        assertThat(count("SELECT count(*) FROM file_info WHERE upper(file_name) = upper('" + name + "')")).isEqualTo(1);
    }

    @Test
    @DisplayName("two first PUTs of one key are the file and its second version")
    void twoFirstPutsOfOneKey() throws Exception {
        String name = "firstput" + TestData.nextSequence();
        assertThat(during(() -> putByKey(name), () -> putByKey(name))).isNull();
        assertThat(jdbc.queryForObject("SELECT last_version FROM file_info WHERE file_name = ?", Integer.class, name)).isEqualTo(2);
    }

    @Test
    @DisplayName("a folder deleted as empty while a file is uploaded into it is refused: the file stays, and no bin entry names it")
    void anEmptyFolderDeletedDuringAnUpload() throws Exception {
        int doomed = folderService.create(folder.getId(), "Empty" + TestData.nextSequence(), null, null, null, userId).id();
        String name = "late" + TestData.nextSequence();
        assertThat(during(() -> newFile(doomed, name), () -> trash.deleteFolder(doomed, userId, false, 0)))
                .isInstanceOf(DependencyResourceException.class);
        int id = jdbc.queryForObject("SELECT id FROM file_info WHERE file_name = ?", Integer.class, name);
        assertThat(folderPathOf(id)).doesNotStartWith("/0/");
        assertThat(count("SELECT count(*) FROM trash_entry WHERE folder_id = " + doomed)).isZero();
    }

    @Test
    @DisplayName("a folder deleted with everything counts and records the file uploaded into it at that moment")
    void aTreeDeletedDuringAnUpload() throws Exception {
        int doomed = folderService.create(folder.getId(), "Tree" + TestData.nextSequence(), null, null, null, userId).id();
        String name = "counted" + TestData.nextSequence();
        assertThat(during(() -> newFile(doomed, name), () -> trash.deleteFolder(doomed, userId, true, 10))).isNull();
        int id = jdbc.queryForObject("SELECT id FROM file_info WHERE file_name = ?", Integer.class, name);
        assertThat(jdbc.queryForObject("SELECT files FROM trash_entry WHERE folder_id = ?", Integer.class, doomed)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM file_history WHERE event = 'FILE_DELETED' AND file_info_id = " + id)).isEqualTo(1);
    }

    @Test
    @DisplayName("a label or a quota saved while the folder is deleted waits and finds it gone: the folder stays in the bin")
    void aLabelDuringADelete() throws Exception {
        for (boolean quota : new boolean[]{false, true}) {
            String name = "Label" + TestData.nextSequence();
            int doomed = folderService.create(folder.getId(), name, null, null, null, userId).id();
            assertThat(during(() -> trash.deleteFolder(doomed, userId, true, 10), quota
                    ? () -> homes.setQuota(doomed, 1000L, userId)
                    : () -> folderService.rename(doomed, name, "A label", null, userId))).isInstanceOf(ResourceNotFoundException.class);
            assertThat(jdbc.queryForObject("SELECT path FROM folder WHERE id = ?", String.class, doomed)).startsWith("/0/");
        }
    }

    @Test
    @DisplayName("a new version, or a check-out, in a folder being deleted is refused: the file in the bin is as it was deleted")
    void aVersionInAFolderBeingDeleted() throws Exception {
        String title = "Gone" + TestData.nextSequence();
        int doomed = folderService.create(folder.getId(), title, null, null, null, userId).id();
        int id = newFile(doomed, "kept" + TestData.nextSequence());
        assertThat(during(() -> trash.deleteFolder(doomed, userId, true, 10), () -> fileLockService.checkOut(id, 2, "editing", otherId)))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThat(count("SELECT count(*) FROM file_info WHERE checked_out_by IS NOT NULL AND id = " + id)).isZero();
    }

    @Test
    @DisplayName("two uploads into a folder with room for one: the second is refused once its bytes are written, and leaves none")
    void twoUploadsIntoAQuota() throws Exception {
        int capped = folderService.create(folder.getId(), "Capped" + TestData.nextSequence(), null, null, null, userId).id();
        homes.setQuota(capped, 15L, userId); // each file is 11 bytes
        String second = "second" + TestData.nextSequence();
        assertThat(during(() -> newFile(capped, "one" + TestData.nextSequence()), () -> newFile(capped, second)))
                .isInstanceOf(QuotaExceededException.class);
        assertThat(count("SELECT count(*) FROM file_info WHERE folder_id = " + capped)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- helpers

    private void putByKey(String name) {
        String bucket = jdbc.queryForObject("SELECT a.name FROM folder a, folder d WHERE d.id = ? AND a.depth = 1 AND d.path LIKE a.path || '%'",
                String.class, folder.getId());
        String prefix = jdbc.queryForObject("SELECT key_path FROM folder WHERE id = ?", String.class, folder.getId());
        objects.put(bucket, prefix + name + "/" + name + ".txt", new MockMultipartFile("file", name + ".txt", "text/plain",
                "put by key".getBytes(StandardCharsets.UTF_8)), userId);
    }

    private long revisionsOf(int fileId) {
        return count("SELECT count(*) FROM file_details WHERE file_info_id = " + fileId);
    }

    /**
     * Runs {@code first} and keeps its transaction open; starts {@code second}, which must wait for it; commits the
     * first, and answers what the second failed with - null when it did not.
     */
    private Throwable during(Runnable first, Runnable second) throws Exception {
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        CompletableFuture<Void> holding = CompletableFuture.runAsync(() -> transactions.executeWithoutResult(status -> {
            first.run();
            written.countDown();
            await(commit);
        }));
        try {
            assertThat(written.await(30, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<Throwable> waiting = CompletableFuture.supplyAsync(() -> failureOf(second));
            Thread.sleep(700);
            assertThat(waiting).as("the second waits for the first").isNotDone();
            commit.countDown();
            holding.get(30, TimeUnit.SECONDS);
            return waiting.get(30, TimeUnit.SECONDS);
        } finally {
            commit.countDown();
        }
    }

    private static Throwable failureOf(Runnable work) {
        try {
            work.run();
            return null;
        } catch (Throwable e) {
            return e;
        }
    }

    private static void inAnotherTransaction(Runnable work) {
        try {
            CompletableFuture.runAsync(work).get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private int newFile(int folderId, String name) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription("concurrency");
        request.setFolderId(folderId);
        request.setMultipartFile(new MockMultipartFile("file", name + ".txt", "text/plain",
                "concurrency".getBytes(StandardCharsets.UTF_8)));
        return fileService.createNewFile(request, userId, FileService.PRIVATE).getFileInfoId();
    }

    private String folderPathOf(int fileId) {
        return jdbc.queryForObject("SELECT f.path FROM file_info i JOIN folder f ON f.id = i.folder_id WHERE i.id = ?",
                String.class, fileId);
    }

    private long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}

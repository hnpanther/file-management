package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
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
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * More uploads at once than the pool has connections (issue 170): each holds one while its bytes are written, and the
 * note of the write is committed on another. When both came from one pool of six, half of six uploads failed and
 * nineteen of twenty-four; from the journal's own ({@link JournalConnections}) every one of them is stored.
 */
@SpringBootTest
@TestPropertySource(properties = {"spring.datasource.hikari.maximum-pool-size=6",
        "spring.datasource.hikari.connection-timeout=10000"})
class UploadsAtOnceTest extends DatabaseSupport {

    @Autowired
    private FileService fileService;
    @Autowired
    private StorageWriter writer;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("four times as many uploads as connections: every one is stored, and no note is left")
    void allAreStored() throws Exception {
        int[] userId = new int[1];
        Folder folder = transactions.execute(status -> {
            User writer = userRepository.save(TestData.user());
            userId[0] = writer.getId();
            return FolderFixture.chain(folderRepository, tagGroupRepository, writer).tag();
        });
        int atOnce = 24;
        CyclicBarrier together = new CyclicBarrier(atOnce);
        List<Future<Integer>> uploads = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(atOnce)) {
            for (int i = 0; i < atOnce; i++) {
                String name = "atonce" + TestData.nextSequence();
                uploads.add(threads.submit(() -> {
                    together.await(30, TimeUnit.SECONDS);
                    FileInfoDTO request = new FileInfoDTO();
                    request.setDescription("at once");
                    request.setFolderId(folder.getId());
                    request.setMultipartFile(new MockMultipartFile("file", name + ".txt", "text/plain",
                            name.getBytes(StandardCharsets.UTF_8)));
                    return fileService.createNewFile(request, userId[0], FileService.PRIVATE).getFileInfoId();
                }));
            }
            for (Future<Integer> upload : uploads) {
                assertThat(upload.get(60, TimeUnit.SECONDS)).isPositive();
            }
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_info WHERE folder_id = ?", Integer.class, folder.getId()))
                .isEqualTo(atOnce);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_storage_write", Integer.class)).isZero();
    }

    @Test
    @DisplayName("more large uploads at once than the journal has connections: a note takes one for a moment, not for the upload")
    void aNoteDoesNotHoldItsConnection() throws Exception {
        int atOnce = JournalConnections.SIZE + 1;
        CyclicBarrier allWritten = new CyclicBarrier(atOnce);
        List<Future<?>> uploads = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(atOnce)) {
            for (int i = 0; i < atOnce; i++) {
                String key = "files/s000/1/rev/v1/slow" + TestData.nextSequence() + ".txt";
                uploads.add(threads.submit(() -> transactions.executeWithoutResult(status -> {
                    writer.write(key, new java.io.ByteArrayInputStream(new byte[]{1}));
                    try {
                        // Every one of them has written, and none has ended: as large uploads side by side.
                        allWritten.await(8, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new IllegalStateException("not all wrote at once", e);
                    }
                    status.setRollbackOnly();
                })));
            }
            for (Future<?> upload : uploads) {
                upload.get(60, TimeUnit.SECONDS);
            }
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_storage_write", Integer.class)).isZero();
    }
}

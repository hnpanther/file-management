package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.file.persistence.FileHistoryRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies {@link FileLockService#sweepExpiredLocks()} clears committed expired locks and leaves
 * active locks untouched (roadmap 13.4).
 */
@SpringBootTest
class FileLockSweeperTest extends DatabaseSupport {

    @Autowired
    private FileLockService fileLockService;
    @Autowired
    private FileService fileService;
    @Autowired
    private FileInfoRepository fileInfoRepository;
    @Autowired
    private FileHistoryRepository fileHistoryRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private JdbcTemplate jdbc;

    private int adminId;
    private Folder folder;
    private Integer expiredFileId;
    private Integer activeFileId;

    @BeforeEach
    void setUp() {
        User operator = userRepository.save(TestData.user());
        adminId = operator.getId();

        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, operator).subCategory();
        folder = FolderFixture.tag(folderRepository, sub, operator, "sweep" + TestData.nextSequence());
    }

    @AfterEach
    void cleanUp() {
        for (Integer id : new Integer[]{expiredFileId, activeFileId}) {
            if (id != null) {
                jdbc.update("DELETE FROM file_tag WHERE file_info_id = ?", id);
                jdbc.update("DELETE FROM file_details WHERE file_info_id = ?", id);
                jdbc.update("DELETE FROM file_info WHERE id = ?", id);
            }
        }
    }

    @Test
    @DisplayName("sweeper clears expired locks and records FILE_LOCK_EXPIRED while leaving active locks intact")
    void sweepsOnlyExpiredLocks() {
        expiredFileId = upload("expired" + TestData.nextSequence() + ".txt").getFileInfoId();
        activeFileId = upload("active" + TestData.nextSequence() + ".txt").getFileInfoId();

        fileLockService.checkOut(expiredFileId, 4, "will expire", adminId);
        fileLockService.checkOut(activeFileId, 24, "still active", adminId);

        // Expire the first lock in PostgreSQL
        jdbc.update("UPDATE file_info SET checked_out_expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(10, ChronoUnit.MINUTES)), expiredFileId);

        int cleared = fileLockService.sweepExpiredLocks();
        assertThat(cleared).isGreaterThanOrEqualTo(1);

        assertThat(fileLockService.statusOf(expiredFileId, adminId).locked()).isFalse();
        assertThat(fileLockService.statusOf(activeFileId, adminId).locked()).isTrue();

        String extId = fileInfoRepository.findById(expiredFileId).orElseThrow().getExternalId();
        assertThat(fileHistoryRepository.findByFile(extId, PageRequest.of(0, 20)).getContent())
                .extracting(FileHistory::getEvent)
                .contains(FileEvent.FILE_LOCK_EXPIRED);
    }

    private FileDetailsDTO upload(String filename) {
        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(folder.getId());
        dto.setDescription("sweeper test");
        dto.setMultipartFile(new MockMultipartFile("multipartFile", filename, "text/plain",
                "data".getBytes(StandardCharsets.UTF_8)));
        return fileService.createNewFile(dto, adminId, FileService.PRIVATE);
    }
}

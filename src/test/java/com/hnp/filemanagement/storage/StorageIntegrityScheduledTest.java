package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Incremental cursor and wrap-around behaviour when {@code filemanagement.storage.integrity-check.enabled=true}
 * with a bounded batch window (roadmap 13.2).
 */
@SpringBootTest
@TestPropertySource(properties = {
        "filemanagement.storage.integrity-check.enabled=true",
        "filemanagement.storage.integrity-check.batch-size=1",
        "filemanagement.storage.integrity-check.max-batches-per-run=1"
})
class StorageIntegrityScheduledTest extends DatabaseSupport {

    @Autowired
    private StorageIntegrityService underTest;
    @Autowired
    private FileService fileService;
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
    private final List<Integer> createdFileIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM storage_integrity_finding");
        jdbc.update("DELETE FROM storage_integrity_run");
        User operator = userRepository.save(TestData.user());
        adminId = operator.getId();

        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, operator).subCategory();
        folder = FolderFixture.tag(folderRepository, sub, operator, "schedint" + TestData.nextSequence());
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM storage_integrity_finding");
        jdbc.update("DELETE FROM storage_integrity_run");
        for (Integer fileId : createdFileIds) {
            jdbc.update("DELETE FROM file_tag WHERE file_info_id = ?", fileId);
            jdbc.update("DELETE FROM file_details WHERE file_info_id = ?", fileId);
            jdbc.update("DELETE FROM file_info WHERE id = ?", fileId);
        }
        createdFileIds.clear();
    }

    @Test
    @DisplayName("scheduled incremental runs advance cursor one batch at a time and wrap back to 0 at end")
    void scheduledRunsAdvanceCursorAndWrap() {
        assertThat(underTest.isScheduledEnabled()).isTrue();
        upload("schedA" + TestData.nextSequence() + ".txt", "content A");
        upload("schedB" + TestData.nextSequence() + ".txt", "content B");

        StorageIntegrityService.Summary run1 = underTest.runScheduled().orElseThrow();
        assertThat(run1.triggerKind()).isEqualTo(StorageIntegrityRun.TriggerKind.SCHEDULED);
        assertThat(run1.fullScan()).isFalse();
        assertThat(run1.checkedCount()).isEqualTo(1);
        assertThat(run1.lastFileDetailsId()).isPositive();

        StorageIntegrityService.Summary run2 = underTest.runScheduled().orElseThrow();
        assertThat(run2.checkedCount()).isEqualTo(1);
        assertThat(run2.lastFileDetailsId()).isGreaterThan(run1.lastFileDetailsId());

        // Eventually reaching the end wraps around to the first revision again
        Integer totalRows = jdbc.queryForObject("SELECT COUNT(*) FROM file_details", Integer.class);
        int limit = (totalRows == null ? 0 : totalRows) + 5;
        int safety = 0;
        boolean wrapped = false;
        StorageIntegrityService.Summary prev = run2;
        while (safety++ < limit) {
            StorageIntegrityService.Summary next = underTest.runScheduled().orElseThrow();
            if (next.lastFileDetailsId() == 0 || next.lastFileDetailsId() <= run1.lastFileDetailsId()) {
                wrapped = true;
                break;
            }
            assertThat(next.lastFileDetailsId()).isGreaterThan(prev.lastFileDetailsId());
            prev = next;
        }
        assertThat(wrapped).as("cursor must wrap back to start after scanning all revisions").isTrue();
    }

    private FileDetailsDTO upload(String filename, String content) {
        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(folder.getId());
        dto.setDescription("scheduled integrity test");
        dto.setMultipartFile(new MockMultipartFile("multipartFile", filename, "text/plain",
                content.getBytes(StandardCharsets.UTF_8)));
        FileDetailsDTO created = fileService.createNewFile(dto, adminId, FileService.PRIVATE);
        createdFileIds.add(created.getFileInfoId());
        return created;
    }
}

package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.StorageRootSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link StorageIntegrityService} against PostgreSQL and the real filesystem blob store (roadmap 13.2):
 * disabled by default for scheduled runs, detects healthy blobs, missing blobs, tampered/corrupted
 * bytes (SHA-256 mismatch), and skips revisions without a recorded checksum.
 */
@SpringBootTest
class StorageIntegrityServiceTest extends DatabaseSupport {

    @Autowired
    private StorageIntegrityService underTest;
    @Autowired
    private StorageIntegrityProperties properties;
    @Autowired
    private FileService fileService;
    @Autowired
    private FileDetailsRepository fileDetailsRepository;
    @Autowired
    private BlobStore blobStore;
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
    private final java.util.List<Integer> createdFileIds = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() {
        // Never commit an ADMIN role into the shared Testcontainers database: @Transactional sibling
        // tests insert their own ADMIN role and fail uq_role_role_name if one is already committed.
        // Folder access is off by default in tests, so a plain user has full write access.
        User operator = userRepository.save(TestData.user());
        adminId = operator.getId();

        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, operator).subCategory();
        folder = FolderFixture.tag(folderRepository, sub, operator, "integrity" + TestData.nextSequence());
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
    @DisplayName("scheduled background integrity checking is OFF by default")
    void disabledByDefault() {
        assertThat(properties.enabled()).isFalse();
        assertThat(underTest.isScheduledEnabled()).isFalse();
        assertThat(underTest.runScheduled()).isEmpty();
    }

    @Test
    @DisplayName("full scan verifies healthy files and detects missing blobs, corrupted bytes, and skips null checksums")
    void detectsHealthyMissingCorruptedAndSkipped() throws Exception {
        FileDetailsDTO healthy = upload("healthy" + TestData.nextSequence() + ".txt", "untouched healthy content");
        FileDetailsDTO missing = upload("missing" + TestData.nextSequence() + ".txt", "content that will vanish");
        FileDetailsDTO tampered = upload("tampered" + TestData.nextSequence() + ".txt", "original authentic bytes");
        FileDetailsDTO noChecksum = upload("nochecksum" + TestData.nextSequence() + ".txt", "legacy revision without sha256");

        FileDetails missingRow = fileDetailsRepository.findById(missing.getId()).orElseThrow();
        FileDetails tamperedRow = fileDetailsRepository.findById(tampered.getId()).orElseThrow();
        String expectedTamperedSha = tamperedRow.getChecksumSha256();

        // Simulate missing blob on disk
        blobStore.delete(StorageKey.of(missingRow.getStorageKey()));
        // Simulate silent bit-rot / tampering on disk (delete first because BlobStore.put refuses overwrite)
        StorageKey tamperedKey = StorageKey.of(tamperedRow.getStorageKey());
        blobStore.delete(tamperedKey);
        blobStore.put(tamperedKey,
                new java.io.ByteArrayInputStream("CORRUPTED BYTES!".getBytes(StandardCharsets.UTF_8)));
        // Simulate legacy revision without checksum
        jdbc.update("UPDATE file_details SET checksum_sha256 = NULL WHERE id = ?", noChecksum.getId());

        StorageIntegrityService.Summary summary = underTest.runManual(adminId, true);

        assertThat(summary.alreadyRunning()).isFalse();
        assertThat(summary.status()).isEqualTo(StorageIntegrityRun.Status.COMPLETED);
        assertThat(summary.fullScan()).isTrue();
        assertThat(summary.okCount()).isGreaterThanOrEqualTo(1);
        assertThat(summary.missingCount()).isGreaterThanOrEqualTo(1);
        assertThat(summary.mismatchCount()).isGreaterThanOrEqualTo(1);
        assertThat(summary.skippedCount()).isGreaterThanOrEqualTo(1);
        assertThat(summary.totalIssues()).isGreaterThanOrEqualTo(2);

        List<StorageIntegrityService.Finding> ourFindings = underTest.findingsOf(summary.runId()).stream()
                .filter(f -> createdFileIds.contains(f.fileInfoId()))
                .toList();
        assertThat(ourFindings).hasSize(2);
        assertThat(ourFindings).anySatisfy(f -> {
            assertThat(f.fileDetailsId()).isEqualTo(missing.getId());
            assertThat(f.kind()).isEqualTo(StorageIntegrityFinding.FindingKind.MISSING);
            assertThat(f.storageKey()).isEqualTo(missingRow.getStorageKey());
        });
        assertThat(ourFindings).anySatisfy(f -> {
            assertThat(f.fileDetailsId()).isEqualTo(tampered.getId());
            assertThat(f.kind()).isEqualTo(StorageIntegrityFinding.FindingKind.MISMATCH);
            assertThat(f.expectedSha256()).isEqualTo(expectedTamperedSha);
            assertThat(f.actualSha256()).isNotBlank().isNotEqualTo(expectedTamperedSha);
        });

        Optional<StorageIntegrityService.Summary> latest = underTest.latestRun();
        assertThat(latest).isPresent();
        assertThat(latest.get().runId()).isEqualTo(summary.runId());
        assertThat(healthy.getId()).isPositive();
    }

    private FileDetailsDTO upload(String filename, String content) {
        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(folder.getId());
        dto.setDescription("integrity test");
        dto.setMultipartFile(new MockMultipartFile("multipartFile", filename, "text/plain",
                content.getBytes(StandardCharsets.UTF_8)));
        FileDetailsDTO created = fileService.createNewFile(dto, adminId, FileService.PRIVATE);
        createdFileIds.add(created.getFileInfoId());
        return created;
    }
}

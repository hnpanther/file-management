package com.hnp.filemanagement.file.domain;

import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileHistoryRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.validation.ValidationUtil;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.trash.Trash;
import com.hnp.filemanagement.trash.TrashEntry;
import com.hnp.filemanagement.trash.TrashRestore;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies the unified length contract across {@code content_kind}, {@code file_info},
 * {@code file_details}, {@code file_history}, and recycle-bin restore (issue 195).
 */
@SpringBootTest
@Transactional
class FileLengthContractTest extends DatabaseSupport {

    @Autowired
    private ContentKindService contentKindService;
    @Autowired
    private UploadPolicyService uploadPolicyService;
    @Autowired
    private FileService fileService;
    @Autowired
    private FileInfoRepository fileInfoRepository;
    @Autowired
    private FileDetailsRepository fileDetailsRepository;
    @Autowired
    private FileHistoryRepository fileHistoryRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private Trash trash;
    @Autowired
    private TrashRestore trashRestore;
    @Autowired
    private EntityManager entityManager;

    @Value("${filemanagement.base-dir}")
    private String baseDir;

    private int userId;
    private int folderId;
    private java.util.Map<String, Long> allowedExtensionsMb;

    @BeforeEach
    void setUp() {
        User user = userRepository.save(TestData.user());
        userId = user.getId();
        folderId = FolderFixture.chain(folderRepository, tagGroupRepository, user).tagId();
        allowedExtensionsMb = new java.util.LinkedHashMap<>();
        allowedExtensionsMb.put("txt", 5L);
    }

    @AfterTransaction
    void resetRegistry() {
        contentKindService.refreshRegistry();
    }

    @Test
    @DisplayName("custom extensions of 10, 11, and 16 characters and >100-character media types store cleanly in file_details and file_history")
    void longExtensionsAndMediaTypesPersistCleanly() {
        String longMediaType = "application/vnd.organization.document-management.custom-archive-format-specification."
                + "v2026-extended-metadata-container-payload-type-140";
        assertThat(longMediaType.length()).isGreaterThan(100).isLessThanOrEqualTo(ValidationUtil.MAX_MEDIA_TYPE_LENGTH);

        registerAndAllow("ext10chars", "text/x-ext10");
        registerAndAllow("ext11charss", longMediaType);
        registerAndAllow("ext16character16", longMediaType);

        FileDetailsDTO d10 = upload("report10.ext10chars");
        FileDetailsDTO d11 = upload("report11.ext11charss");
        FileDetailsDTO d16 = upload("report16.ext16character16");

        entityManager.flush();
        entityManager.clear();

        FileDetails stored10 = fileDetailsRepository.findById(d10.getId()).orElseThrow();
        FileDetails stored11 = fileDetailsRepository.findById(d11.getId()).orElseThrow();
        FileDetails stored16 = fileDetailsRepository.findById(d16.getId()).orElseThrow();

        assertThat(stored10.getFileExtension()).isEqualTo("ext10chars");
        assertThat(stored11.getFileExtension()).isEqualTo("ext11charss");
        assertThat(stored11.getContentType()).isEqualTo(longMediaType);
        assertThat(stored16.getFileExtension()).isEqualTo("ext16character16");
        assertThat(stored16.getContentType()).isEqualTo(longMediaType);

        assertThat(fileHistoryRepository.findAll())
                .extracting(FileHistory::getFileExtension)
                .contains("ext10chars", "ext11charss", "ext16character16");
    }

    @Test
    @DisplayName("a media type longer than 255 characters is refused by ContentKindService with a validation error")
    void overLongMediaTypeIsRefused() {
        String tooLong = "application/" + "x".repeat(ValidationUtil.MAX_MEDIA_TYPE_LENGTH);
        ContentKindForm form = textKindForm("validkind", tooLong);

        assertThatThrownBy(() -> contentKindService.add(form, userId))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(ex -> assertThat(((InvalidDataException) ex).getMessageCode())
                        .contains("contentKind.invalid.mediaTypeTooLong"));
    }

    @Test
    @DisplayName("full names of 100 characters (including Persian and 16-char extension) succeed; 101 characters fail without writing a blob")
    void exactBoundaryNamesAndZeroOrphanBlobsOnRefusal() throws IOException {
        registerAndAllow("ext16character16", "text/x-ext16");

        // 83 Persian chars + '.' + 16-char extension = 100 chars exact boundary.
        String persianTitle83 = "گ".repeat(83);
        String exact100 = persianTitle83 + ".ext16character16";
        assertThat(exact100).hasSize(100);

        FileDetailsDTO stored = upload(exact100);
        entityManager.flush();
        assertThat(fileDetailsRepository.findById(stored.getId()).orElseThrow().getFileName()).isEqualTo(exact100);

        long blobsBeforeRefusal = countStoredFiles();

        // 84 Persian chars + '.' + 16-char extension = 101 chars: refused before any blob write.
        String over101 = "گ".repeat(84) + ".ext16character16";
        assertThat(over101).hasSize(101);
        assertThatThrownBy(() -> upload(over101))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(ex -> assertThat(((InvalidDataException) ex).getMessageCode())
                        .contains("upload.invalid.nameTooLong"));

        // 97 ASCII chars + ".txt" = 101 chars: also refused before any blob write.
        String over101Txt = "a".repeat(97) + ".txt";
        assertThat(over101Txt).hasSize(101);
        assertThatThrownBy(() -> upload(over101Txt))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(ex -> assertThat(((InvalidDataException) ex).getMessageCode())
                        .contains("upload.invalid.nameTooLong"));

        // 17-char extension: refused before any blob write.
        assertThatThrownBy(() -> upload("doc." + "e".repeat(17)))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(ex -> assertThat(((InvalidDataException) ex).getMessageCode())
                        .contains("upload.invalid.extensionTooLong"));

        assertThat(countStoredFiles()).as("refused uploads must leave no new blob on disk")
                .isEqualTo(blobsBeforeRefusal);
    }

    @Test
    @DisplayName("trash restore validates the actual longest extension of a file's revisions and checks restored revision length")
    void trashRestoreEnforcesActualExtensionLengths() {
        registerAndAllow("ext16character16", "text/x-ext16");

        // File with both .txt and .ext16character16 revisions.
        FileDetailsDTO v1Txt = upload("doc.txt");
        int fileId = v1Txt.getFileInfoId();

        FileUploadDTO format = new FileUploadDTO();
        format.setFileId(fileId);
        format.setFileDetailsId(v1Txt.getId());
        format.setFileName("doc");
        format.setFileNameWithoutExtension("doc");
        format.setVersion(1);
        format.setType("format");
        format.setFileDetailsDescription("long extension format");
        format.setMultipartFile(new MockMultipartFile("multipartFile", "doc.ext16character16",
                "text/plain", "long-ext-content".getBytes(StandardCharsets.UTF_8)));
        fileService.createNewFileDetails(format, userId);
        entityManager.flush();

        // Bin the whole file: replacement title of 84 chars would make 84 + 1 + 16 = 101 > 100.
        FileInfo file = fileInfoRepository.findById(fileId).orElseThrow();
        TrashEntry fileEntry = trash.binFile(file, userId);
        entityManager.flush();

        String title84 = "ف".repeat(84);
        assertThatThrownBy(() -> trashRestore.restore(fileEntry.getId(), null, title84, userId))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(ex -> assertThat(((InvalidDataException) ex).getMessageCode())
                        .contains("trash.restore.nameTooLong"));

        // 83 chars fits every revision (83 + 1 + 16 = 100).
        String title83 = "ف".repeat(83);
        trashRestore.restore(fileEntry.getId(), null, title83, userId);
        entityManager.flush();
        entityManager.clear();

        FileInfo restoredFile = fileInfoRepository.findById(fileId).orElseThrow();
        assertThat(restoredFile.getFileName()).isEqualTo(title83);
        assertThat(restoredFile.getFileDetailsList())
                .extracting(FileDetails::getFileName)
                .containsExactlyInAnyOrder(title83 + ".txt", title83 + ".ext16character16");

        // Now bin only the 16-char extension revision, then rename the live file via bin+restore
        // to 90 chars (valid for remaining .txt: 90 + 1 + 3 = 94 <= 100).
        FileDetails longExtRev = restoredFile.getFileDetailsList().stream()
                .filter(d -> "ext16character16".equals(d.getFileExtension()))
                .findFirst().orElseThrow();
        TrashEntry revEntry = trash.binRevision(restoredFile, longExtRev, userId);
        entityManager.flush();
        entityManager.clear();

        FileInfo liveWithTxtOnly = fileInfoRepository.findById(fileId).orElseThrow();
        TrashEntry secondFileEntry = trash.binFile(liveWithTxtOnly, userId);
        entityManager.flush();
        String title90 = "ن".repeat(90);
        trashRestore.restore(secondFileEntry.getId(), null, title90, userId);
        entityManager.flush();
        entityManager.clear();

        // Restoring the binned 16-char revision back onto the 90-char file (90 + 1 + 16 = 107 > 100)
        // must fail cleanly with a validation exception, not a database error.
        assertThatThrownBy(() -> trashRestore.restore(revEntry.getId(), null, null, userId))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(ex -> assertThat(((InvalidDataException) ex).getMessageCode())
                        .contains("trash.restore.revisionNameTooLong"));
    }

    // ---------------------------------------------------------------- helpers

    private void registerAndAllow(String extension, String mediaType) {
        contentKindService.add(textKindForm(extension, mediaType), userId);
        allowedExtensionsMb.put(extension, 5L);
        uploadPolicyService.saveGlobal(allowedExtensionsMb, userId);
    }

    private static ContentKindForm textKindForm(String extension, String mediaType) {
        ContentKindForm form = new ContentKindForm();
        form.setExtension(extension);
        form.setMediaType(mediaType);
        form.setTextOnly(true);
        form.setDescription("test kind " + extension);
        return form;
    }

    private FileDetailsDTO upload(String originalFilename) {
        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(folderId);
        dto.setDescription("length contract test");
        dto.setMultipartFile(new MockMultipartFile("multipartFile", originalFilename,
                "text/plain", ("content of " + originalFilename).getBytes(StandardCharsets.UTF_8)));
        return fileService.createNewFile(dto, userId, FileService.PRIVATE);
    }

    private long countStoredFiles() throws IOException {
        Path root = Path.of(baseDir);
        if (!Files.exists(root)) {
            return 0;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile).count();
        }
    }
}

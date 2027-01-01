package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderClassAssignment;
import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.form.FormMode;
import com.hnp.filemanagement.form.FormTarget;
import com.hnp.filemanagement.form.MetadataFormSettings;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Issue 194: format uploads must verify that the reference {@code fileDetailsId} belongs to the
 * target {@code fileInfoId} (not just another file with the same name), and must inherit metadata
 * from the selected reference revision rather than from the file's newest revision — both in
 * {@link FileService} and when pre-filling the create-format page in {@link FileController}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = "filemanagement.folder-access.enabled=false")
class FormatMetadataInheritanceTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private FileService fileService;
    @Autowired
    private FolderService folderService;
    @Autowired
    private FolderClassService folderClassService;
    @Autowired
    private FolderClassAssignment folderClassAssignment;
    @Autowired
    private MetadataFormSettings metadataFormSettings;
    @Autowired
    private FileDetailsRepository fileDetailsRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private EntityManager entityManager;

    private User admin;
    private Folder folderOne;
    private Folder folderTwo;

    @BeforeEach
    void setUp() {
        admin = userRepository.save(TestData.user());
        Folder top = FolderFixture.chain(folderRepository, tagGroupRepository, admin).category();
        int classId = folderClassService.create(
                new FolderClassService.Definition("FmtClass_" + TestData.nextSequence(), "کلاس فرم",
                        false, "NONE", null, List.of()), admin.getId());
        metadataFormSettings.save(classId, FormTarget.FILE, FormMode.WARN,
                List.of(new MetadataFormSettings.Row("edition", "نسخه سند", "TEXT", false, null, null, null, null)),
                admin.getId());
        int idOne = folderService.create(top.getId(), "FolderOne_" + TestData.nextSequence(), null, null, null, admin.getId()).id();
        folderClassAssignment.set(idOne, classId, admin.getId());
        folderOne = folderRepository.findById(idOne).orElseThrow();
        int idTwo = folderService.create(top.getId(), "FolderTwo_" + TestData.nextSequence(), null, null, null, admin.getId()).id();
        folderClassAssignment.set(idTwo, classId, admin.getId());
        folderTwo = folderRepository.findById(idTwo).orElseThrow();
    }

    @Test
    @DisplayName("a format upload rejects another same-named file's fileDetailsId, inherits v1 metadata for v1 format, and v2 metadata for v3")
    void formatRejectsForeignRevisionAndInheritsSelectedVersionMetadata() throws Exception {
        String baseName = "shared_contract_" + TestData.nextSequence();

        // File A in folderOne: v1 (edition=alpha-v1-edition) and v2 (edition=beta-v2-edition).
        FileDetailsDTO fileAv1 = uploadNew(folderOne.getId(), baseName + ".txt", "{\"edition\":\"alpha-v1-edition\"}");
        int fileAId = fileAv1.getFileInfoId();
        uploadVersion(fileAId, baseName + ".txt", 2, "{\"edition\":\"beta-v2-edition\"}");

        // File B in folderTwo: exact same file name, v1 (edition=other-file-edition).
        FileDetailsDTO fileBv1 = uploadNew(folderTwo.getId(), baseName + ".txt", "{\"edition\":\"other-file-edition\"}");
        entityManager.flush();
        entityManager.clear();

        // 1. Service rejects adding a format to File A using File B's fileDetailsId (even though names & versions match).
        FileUploadDTO foreignFormat = formatUpload(fileAId, fileBv1.getId(), baseName, "pdf", 1, null);
        assertThatThrownBy(() -> fileService.createNewFileDetails(foreignFormat, admin.getId()))
                .isInstanceOf(InvalidDataException.class)
                .hasMessageContaining("invalid fileDetailsId");
        assertThat(fileDetailsRepository.existsByFileInfoAndVersionAndFormat(fileAId, 1, "pdf")).isFalse();

        // 2. Service rejects mismatched version for File A's own v1 reference.
        FileUploadDTO wrongVersion = formatUpload(fileAId, fileAv1.getId(), baseName, "pdf", 2, null);
        assertThatThrownBy(() -> fileService.createNewFileDetails(wrongVersion, admin.getId()))
                .isInstanceOf(InvalidDataException.class)
                .hasMessageContaining("version not same");

        // 3. Adding a new format (.pdf) to File A's v1 with no metadata inherits v1's metadata ("alpha-v1-edition"), NOT v2's.
        FileUploadDTO v1Pdf = formatUpload(fileAId, fileAv1.getId(), baseName, "pdf", 1, null);
        fileService.createNewFileDetails(v1Pdf, admin.getId());
        entityManager.flush();
        entityManager.clear();

        FileDetails createdV1Pdf = fileDetailsRepository.findByFileInfoIdIn(List.of(fileAId)).stream()
                .filter(d -> d.getVersion() == 1 && "pdf".equalsIgnoreCase(d.getFileExtension()))
                .findFirst().orElseThrow();
        assertThat(createdV1Pdf.getMetadata()).contains("alpha-v1-edition").doesNotContain("beta-v2-edition");

        // 4. Adding a new version (v3) with no metadata still inherits newest (v2: "beta-v2-edition").
        uploadVersion(fileAId, baseName + ".txt", 3, null);
        entityManager.flush();
        entityManager.clear();
        FileDetails createdV3 = fileDetailsRepository.findByFileInfoIdIn(List.of(fileAId)).stream()
                .filter(d -> d.getVersion() == 3)
                .findFirst().orElseThrow();
        assertThat(createdV3.getMetadata()).contains("beta-v2-edition");

        // 5. GET create page: foreign fileDetailsId returns 400.
        UserDetailsImpl principal = principalOf(admin);
        mockMvc.perform(get("/files/file-info/{id}/file-details/create", fileAId)
                        .param("type", "format")
                        .param("id", String.valueOf(fileBv1.getId()))
                        .param("version-number", "1")
                        .with(user(principal)))
                .andExpect(status().isBadRequest());

        // 6. GET create page for format of v1 pre-fills v1's metadata ("alpha-v1-edition"), not v2/v3 ("beta-v2-edition").
        String formatPage = mockMvc.perform(get("/files/file-info/{id}/file-details/create", fileAId)
                        .param("type", "format")
                        .param("id", String.valueOf(fileAv1.getId()))
                        .param("version-number", "1")
                        .with(user(principal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(formatPage).contains("alpha-v1-edition").doesNotContain("beta-v2-edition");

        // 7. GET create page for new version pre-fills newest revision's metadata ("beta-v2-edition").
        String versionPage = mockMvc.perform(get("/files/file-info/{id}/file-details/create", fileAId)
                        .param("type", "version")
                        .param("id", String.valueOf(fileAv1.getId()))
                        .param("version-number", "3")
                        .with(user(principal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(versionPage).contains("beta-v2-edition");
    }

    private FileDetailsDTO uploadNew(int folderId, String fileName, String metadata) {
        FileInfoDTO dto = new FileInfoDTO();
        dto.setDescription("desc");
        dto.setFileNameDescription(fileName);
        dto.setFolderId(folderId);
        dto.setMetadata(metadata);
        dto.setMultipartFile(new MockMultipartFile("file", fileName, "text/plain",
                ("content of " + fileName).getBytes(StandardCharsets.UTF_8)));
        return fileService.createNewFile(dto, admin.getId(), FileService.PRIVATE);
    }

    private void uploadVersion(int fileId, String fileName, int version, String metadata) {
        String name = fileName.substring(0, fileName.lastIndexOf('.'));
        FileUploadDTO dto = new FileUploadDTO();
        dto.setFileId(fileId);
        dto.setFileName(name);
        dto.setFileNameWithoutExtension(name);
        dto.setVersion(version);
        dto.setType("version");
        dto.setFileDetailsDescription("v" + version);
        dto.setMetadata(metadata);
        dto.setMultipartFile(new MockMultipartFile("file", fileName, "text/plain",
                ("v" + version).getBytes(StandardCharsets.UTF_8)));
        fileService.createNewFileDetails(dto, admin.getId());
    }

    private static FileUploadDTO formatUpload(int fileId, int fileDetailsId, String baseName,
                                              String extension, int version, String metadata) {
        FileUploadDTO dto = new FileUploadDTO();
        dto.setFileId(fileId);
        dto.setFileDetailsId(fileDetailsId);
        dto.setFileName(baseName);
        dto.setFileNameWithoutExtension(baseName);
        dto.setVersion(version);
        dto.setType("format");
        dto.setFileDetailsDescription("format " + extension);
        dto.setMetadata(metadata);
        byte[] bytes = "pdf".equalsIgnoreCase(extension)
                ? "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n%%EOF\n".getBytes(StandardCharsets.US_ASCII)
                : "format bytes".getBytes(StandardCharsets.UTF_8);
        String contentType = "pdf".equalsIgnoreCase(extension) ? "application/pdf" : "text/plain";
        dto.setMultipartFile(new MockMultipartFile("file", baseName + "." + extension, contentType, bytes));
        return dto;
    }

    private static UserDetailsImpl principalOf(User user) {
        UserDetailsImpl details = new UserDetailsImpl();
        details.setId(user.getId());
        details.setUsername(user.getUsername());
        details.setPassword("irrelevant");
        details.setEnabled(1);
        details.setState(0);
        details.setLoginType(0);
        details.setPermissions(List.of(PermissionEnum.ADMIN));
        return details;
    }
}

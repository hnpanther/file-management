package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileLockService;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderQuotaService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies that a failed new-format or new-version upload never corrupts the version field on
 * re-render (e.g. turning format v1 into 0), allows a clean retry, and handles missing version
 * numbers without a {@code NullPointerException} (issue 196).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class NewFileDetailsRetryTest extends DatabaseSupport {

    private static final Pattern VERSION_INPUT = Pattern.compile(
            "<input[^>]*\\bid=\"version\"[^>]*\\bvalue=\"([^\"]*)\"");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private FileService fileService;
    @Autowired
    private FileLockService fileLockService;
    @Autowired
    private FolderQuotaService folderQuotaService;
    @Autowired
    private FileInfoRepository fileInfoRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private EntityManager entityManager;

    private int uploaderId;
    private int otherUserId;
    private int folderId;
    private int fileId;
    private int v1DetailsId;

    @BeforeEach
    void setUp() {
        User uploader = userRepository.save(TestData.user());
        User other = userRepository.save(TestData.user());
        uploaderId = uploader.getId();
        otherUserId = other.getId();
        folderId = FolderFixture.chain(folderRepository, tagGroupRepository, uploader).tagId();

        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(folderId);
        dto.setDescription("initial v1");
        dto.setMultipartFile(new MockMultipartFile("multipartFile", "contract.txt",
                "text/plain", "hello v1".getBytes(StandardCharsets.UTF_8)));
        FileDetailsDTO created = fileService.createNewFile(dto, uploaderId, FileService.PRIVATE);
        fileId = created.getFileInfoId();
        v1DetailsId = created.getId();
    }

    @Test
    @DisplayName("a format upload rejected for wrong filename keeps version 1 and succeeds on retry")
    void failedFormatWrongNameKeepsVersionOneAndRetriesCleanly() throws Exception {
        String failedHtml = mockMvc.perform(formatPost("wrongname.pdf", TestData.bytesFor("wrongname.pdf"), "1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(failedHtml).contains("id=\"warning_message\"");
        String renderedVersion = extractVersionValue(failedHtml);
        assertThat(renderedVersion).isEqualTo("1");

        String retryHtml = mockMvc.perform(formatPost("contract.pdf", TestData.bytesFor("contract.pdf"), renderedVersion))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(retryHtml).contains("id=\"success_message\"");
        entityManager.flush();
        entityManager.clear();

        FileInfo file = fileInfoRepository.findById(fileId).orElseThrow();
        assertThat(file.getFileDetailsList())
                .extracting(FileDetails::getVersion, FileDetails::getFileExtension)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(1, "txt"),
                        org.assertj.core.groups.Tuple.tuple(1, "pdf"));
    }

    @Test
    @DisplayName("a format upload rejected for duplicate format keeps version 1 and succeeds when corrected")
    void failedFormatDuplicateKeepsVersionOneAndRetriesCleanly() throws Exception {
        String duplicateHtml = mockMvc.perform(formatPost("contract.txt", "dup".getBytes(StandardCharsets.UTF_8), "1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(duplicateHtml).contains("id=\"warning_message\"");
        assertThat(extractVersionValue(duplicateHtml)).isEqualTo("1");

        String retryHtml = mockMvc.perform(formatPost("contract.pdf", TestData.bytesFor("contract.pdf"), "1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(retryHtml).contains("id=\"success_message\"");
    }

    @Test
    @DisplayName("a format upload rejected due to a check-out lock keeps version 1")
    void failedFormatLockedKeepsVersionOne() throws Exception {
        fileLockService.checkOut(fileId, null, "editing", otherUserId);

        String lockedHtml = mockMvc.perform(formatPost("contract.pdf", TestData.bytesFor("contract.pdf"), "1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(lockedHtml).contains("id=\"warning_message\"");
        assertThat(extractVersionValue(lockedHtml)).isEqualTo("1");
    }

    @Test
    @DisplayName("a format upload rejected due to folder quota keeps version 1")
    void failedFormatQuotaKeepsVersionOne() throws Exception {
        Folder folder = folderRepository.findById(folderId).orElseThrow();
        folder.setQuotaBytes(1L); // 1 byte quota — exceeded by any file
        folderRepository.saveAndFlush(folder);

        String quotaHtml = mockMvc.perform(formatPost("contract.pdf", TestData.bytesFor("contract.pdf"), "1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(quotaHtml).contains("id=\"warning_message\"");
        assertThat(extractVersionValue(quotaHtml)).isEqualTo("1");
    }

    @Test
    @DisplayName("a failed new-version upload keeps version 2 and advances to 3 only after succeeding")
    void failedNewVersionKeepsTwoAndAdvancesAfterSuccess() throws Exception {
        String failedHtml = mockMvc.perform(versionPost("wrong.txt", "bad".getBytes(StandardCharsets.UTF_8), "2"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(failedHtml).contains("id=\"warning_message\"");
        assertThat(extractVersionValue(failedHtml)).isEqualTo("2");

        String retryHtml = mockMvc.perform(versionPost("contract.txt", "v2 body".getBytes(StandardCharsets.UTF_8), "2"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(retryHtml).contains("id=\"success_message\"");
        assertThat(extractVersionValue(retryHtml)).isEqualTo("3");
    }

    @Test
    @DisplayName("a missing version or fileId parameter returns a clean validation warning with no NullPointerException")
    void missingVersionOrFileIdDoesNotThrowNullPointerException() throws Exception {
        MockMultipartHttpServletRequestBuilder request = multipart("/files/file-info/{id}/file-details", fileId)
                .file(new MockMultipartFile("multipartFile", "contract.pdf", "application/pdf", TestData.bytesFor("contract.pdf")));
        request.param("fileDetailsId", String.valueOf(v1DetailsId))
                .param("fileName", "contract")
                .param("type", "format")
                .param("fileDetailsDescription", "missing version and fileId")
                .with(user(principal()))
                .with(csrf());

        String html = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(html).contains("id=\"warning_message\"");
        assertThat(extractVersionValue(html)).isEqualTo("1");
    }

    // ---------------------------------------------------------------- helpers

    private MockMultipartHttpServletRequestBuilder formatPost(String filename, byte[] bytes, String version) {
        MockMultipartHttpServletRequestBuilder request = multipart("/files/file-info/{id}/file-details", fileId)
                .file(new MockMultipartFile("multipartFile", filename, "application/octet-stream", bytes));
        request.param("fileId", String.valueOf(fileId))
                .param("fileDetailsId", String.valueOf(v1DetailsId))
                .param("fileName", "contract")
                .param("version", version)
                .param("type", "format")
                .param("fileDetailsDescription", "format retry test")
                .with(user(principal()))
                .with(csrf());
        return request;
    }

    private MockMultipartHttpServletRequestBuilder versionPost(String filename, byte[] bytes, String version) {
        MockMultipartHttpServletRequestBuilder request = multipart("/files/file-info/{id}/file-details", fileId)
                .file(new MockMultipartFile("multipartFile", filename, "text/plain", bytes));
        request.param("fileId", String.valueOf(fileId))
                .param("fileDetailsId", String.valueOf(v1DetailsId))
                .param("fileName", "contract")
                .param("version", version)
                .param("type", "version")
                .param("fileDetailsDescription", "version retry test")
                .with(user(principal()))
                .with(csrf());
        return request;
    }

    private static String extractVersionValue(String html) {
        Matcher matcher = VERSION_INPUT.matcher(html);
        assertThat(matcher.find()).as("rendered page contains version input").isTrue();
        return matcher.group(1);
    }

    private UserDetailsImpl principal() {
        UserDetailsImpl userDetails = new UserDetailsImpl();
        userDetails.setId(uploaderId);
        userDetails.setUsername("uploader");
        userDetails.setPassword("irrelevant");
        userDetails.setEnabled(1);
        userDetails.setState(0);
        userDetails.setLoginType(0);
        userDetails.setPermissions(List.of(PermissionEnum.SAVE_NEW_FILE_DETAILS));
        return userDetails;
    }
}

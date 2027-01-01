package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.S3Address;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Roadmap 13.27: the file detail page displays the S3 bucket and object key (with separate copy
 * buttons) beside the external ID under {@code VIEW_FILE_EXTERNAL_ID}, never exposes internal
 * {@code storage_key}, and the exact bucket and key rendered on the page resolve through {@code /s3}
 * — including with Persian names and after renaming a folder.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = "filemanagement.folder-access.enabled=false")
class FileS3AddressPageTest extends DatabaseSupport {

    private static final Pattern BUCKET_ATTR = Pattern.compile("data-s3-bucket=\"([^\"]+)\"");
    private static final Pattern KEY_ATTR = Pattern.compile("data-s3-key=\"([^\"]+)\"");

    @LocalServerPort
    private int port;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private FileService fileService;
    @Autowired
    private FolderService folderService;
    @Autowired
    private ApiKeyService apiKeyService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private FileDetailsRepository fileDetailsRepository;
    @Autowired
    private TransactionTemplate transactions;

    private User owner;
    private Folder topFolder;
    private Folder subFolder;
    private S3Client s3;

    @BeforeEach
    void setUp() {
        owner = userRepository.save(TestData.user());
        FolderFixture.Chain chain = transactions.execute(status ->
                FolderFixture.chain(folderRepository, tagGroupRepository, owner));
        topFolder = chain.category();
        subFolder = folderRepository.findById(
                folderService.create(topFolder.getId(), "پروژه الف", "پروژه الف", null, null, owner.getId()).id()
        ).orElseThrow();

        ApiKeyDTO keyReq = new ApiKeyDTO();
        keyReq.setTitle("s3-page-test-" + TestData.nextSequence());
        keyReq.setKind(ApiKeyKind.S3);
        keyReq.setFolderGrants(List.of(topFolder.getId() + ":READ"));
        ApiKeyCreatedDTO created = apiKeyService.create(keyReq, owner.getId());

        s3 = S3Client.builder()
                .endpointOverride(URI.create("http://localhost:" + port + "/s3"))
                .region(Region.US_EAST_1)
                .forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(created.keyId(), created.credential())))
                .build();
    }

    @AfterEach
    void tearDown() {
        if (s3 != null) {
            s3.close();
        }
    }

    @Test
    @DisplayName("page shows bucket and S3 key (never storage_key) under VIEW_FILE_EXTERNAL_ID, and /s3 serves that exact Persian key before and after folder rename")
    void pageShowsWorkingS3AddressForPersianFileAndAfterFolderRename() throws Exception {
        byte[] content = "محتوای قرارداد فارسی".getBytes(StandardCharsets.UTF_8);
        String persianFile = "قرارداد_فروش_" + TestData.nextSequence() + ".txt";

        FileInfoDTO upload = new FileInfoDTO();
        upload.setDescription("Persian document");
        upload.setFileNameDescription(persianFile);
        upload.setFolderId(subFolder.getId());
        upload.setMultipartFile(new MockMultipartFile("file", persianFile, "text/plain", content));
        FileDetailsDTO saved = fileService.createNewFile(upload, owner.getId(), FileService.PRIVATE);

        String storageKey = fileDetailsRepository.findById(saved.getId()).orElseThrow().getStorageKey();
        String expectedBucket = S3Address.bucketName(topFolder.getName());
        String expectedKeyBefore = "پروژه الف/" + persianFile;

        // 1. User WITHOUT VIEW_FILE_EXTERNAL_ID sees neither bucket/key nor storage_key.
        String withoutPerm = mockMvc.perform(get("/files/file-info/{id}", saved.getFileInfoId())
                        .with(user(principal(owner, PermissionEnum.FILE_INFO_PAGE))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(withoutPerm)
                .doesNotContain("data-s3-bucket-row", "data-s3-key-row", storageKey);

        // 2. User WITH VIEW_FILE_EXTERNAL_ID sees exact bucket + key, hint, and never storage_key.
        String withPerm = mockMvc.perform(get("/files/file-info/{id}", saved.getFileInfoId())
                        .with(user(principal(owner, PermissionEnum.FILE_INFO_PAGE, PermissionEnum.VIEW_FILE_EXTERNAL_ID))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(withPerm)
                .contains("data-s3-bucket-row", "data-s3-key-row", "data-s3-address-hint", saved.getExternalId())
                .doesNotContain(storageKey);

        String pageBucket = extract(BUCKET_ATTR, withPerm);
        String pageKey = extract(KEY_ATTR, withPerm);
        assertThat(pageBucket).isEqualTo(expectedBucket);
        assertThat(pageKey).isEqualTo(expectedKeyBefore);

        // Asking /s3 with the exact bucket & key shown on the page returns the uploaded bytes.
        ResponseBytes<GetObjectResponse> beforeRename = s3.getObjectAsBytes(r -> r.bucket(pageBucket).key(pageKey));
        assertThat(beforeRename.asByteArray()).isEqualTo(content);
        assertThat(beforeRename.response().versionId()).isEqualTo(saved.getExternalId());

        // 3. Rename the folder: page shows the updated S3 key (external ID unchanged) and /s3 serves it.
        folderService.rename(subFolder.getId(), "پروژه ب", "پروژه ب", null, owner.getId());

        String afterRenameHtml = mockMvc.perform(get("/files/file-info/{id}", saved.getFileInfoId())
                        .with(user(principal(owner, PermissionEnum.FILE_INFO_PAGE, PermissionEnum.VIEW_FILE_EXTERNAL_ID))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String updatedBucket = extract(BUCKET_ATTR, afterRenameHtml);
        String updatedKey = extract(KEY_ATTR, afterRenameHtml);
        assertThat(updatedBucket).isEqualTo(expectedBucket);
        assertThat(updatedKey).isEqualTo("پروژه ب/" + persianFile);
        assertThat(afterRenameHtml).contains(saved.getExternalId()).doesNotContain(storageKey);

        ResponseBytes<GetObjectResponse> afterRename = s3.getObjectAsBytes(r -> r.bucket(updatedBucket).key(updatedKey));
        assertThat(afterRename.asByteArray()).isEqualTo(content);
        assertThat(afterRename.response().versionId()).isEqualTo(saved.getExternalId());
    }

    private static String extract(Pattern pattern, String html) {
        Matcher matcher = pattern.matcher(html);
        assertThat(matcher.find()).as("pattern %s should match rendered HTML", pattern).isTrue();
        return matcher.group(1);
    }

    private static UserDetailsImpl principal(User user, PermissionEnum... permissions) {
        UserDetailsImpl details = new UserDetailsImpl();
        details.setId(user.getId());
        details.setUsername(user.getUsername());
        details.setPassword("irrelevant");
        details.setEnabled(1);
        details.setState(0);
        details.setLoginType(0);
        details.setPermissions(List.of(permissions));
        return details;
    }
}

package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.file.domain.UploadChannel;
import com.hnp.filemanagement.file.domain.UploadChannelLimit;
import com.hnp.filemanagement.file.domain.UploadPolicyService;
import com.hnp.filemanagement.file.persistence.UploadChannelLimitRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort;
import com.hnp.filemanagement.s3api.S3Controller;
import com.hnp.filemanagement.settings.domain.AppSettingService;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The largest file each way in takes (roadmap 13.22): one at the limit is stored and one a byte above it is
 * refused, in the words of its protocol, while every other way in takes what it did. Sent as an administrator,
 * or with an administrator's key, whom nothing else here would refuse. The limits are kilobytes, which the
 * page cannot set, so that the bodies are.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.servlet.multipart.max-file-size=3MB",
        "spring.servlet.multipart.max-request-size=4MB",
        "filemanagement.webdav.enabled=true"})
class UploadChannelLimitTest extends DatabaseSupport {

    private static final int LIMIT = 8 * 1024;
    private static final long MB = 1024L * 1024L;
    private static final String SYSTEM_WIDE = "(SELECT id FROM upload_policy WHERE role_id IS NULL AND api_key_id IS NULL)";
    private static final String PASSWORD = "Channel-Limit-Test-1";

    @LocalServerPort
    private int port;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UploadChannelLimitRepository limits;
    @Autowired
    private UploadPolicyService uploadPolicyService;
    @Autowired
    private ApiKeyService apiKeyService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private AppSettingService settings;
    @Autowired
    private DocControlDocumentPort imsDocuments;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JdbcTemplate jdbc;

    private User owner;
    private Folder folder;
    private String bucket;
    private String credential;
    private boolean adminRoleIsMine;
    private List<Map<String, Object>> systemWideRules;
    private List<Map<String, Object>> imsRootFolder;

    @BeforeEach
    void setUp() {
        systemWideRules = jdbc.queryForList("SELECT policy_id, extension, max_size_bytes FROM upload_policy_rule WHERE policy_id = "
                + SYSTEM_WIDE);
        imsRootFolder = jdbc.queryForList("SELECT setting_value FROM app_setting WHERE setting_key = ?", AppSettingService.DOC_CONTROL_ROOT_FOLDER_ID);
        owner = TestData.user();
        owner.setPassword(passwordEncoder.encode(PASSWORD));
        owner.getRoles().add(roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName()).orElseGet(() -> {
            adminRoleIsMine = true;
            return roleRepository.save(TestData.role(FixedRole.ADMIN.roleName()));
        }));
        owner = userRepository.save(owner);
        long n = TestData.nextSequence();
        folder = FolderFixture.category(folderRepository, owner, "Channels" + n,
                tagGroupRepository.save(TestData.tagGroup(owner, "ch" + n)));
        bucket = folder.getName();
        jdbc.update("INSERT INTO user_folder (user_id, folder_id, permission) VALUES (?, ?, 'WRITE')", owner.getId(), folder.getId());
        credential = key(ApiKeyKind.V1).credential();
    }

    @AfterEach
    void leaveNothingBehind() {
        // This class commits, and the tests after it have the same database: the system-wide policy and the IMS
        // folder as they were, and no ADMIN role, which they make themselves.
        RequestContextHolder.resetRequestAttributes();
        limits.deleteAll();
        jdbc.update("DELETE FROM upload_policy_rule WHERE policy_id = " + SYSTEM_WIDE);
        systemWideRules.forEach(rule -> jdbc.update("INSERT INTO upload_policy_rule (policy_id, extension, max_size_bytes) VALUES (?, ?, ?)",
                rule.get("policy_id"), rule.get("extension"), rule.get("max_size_bytes")));
        jdbc.update("DELETE FROM app_setting WHERE setting_key = ?", AppSettingService.DOC_CONTROL_ROOT_FOLDER_ID);
        imsRootFolder.forEach(setting -> jdbc.update("INSERT INTO app_setting (setting_key, setting_value) VALUES (?, ?)",
                AppSettingService.DOC_CONTROL_ROOT_FOLDER_ID, setting.get("setting_value")));
        if (adminRoleIsMine) {
            int role = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName()).orElseThrow().getId();
            jdbc.update("DELETE FROM user_role WHERE role_id = ?", role);
            jdbc.update("DELETE FROM role WHERE id = ?", role);
        }
    }

    private ApiKeyCreatedDTO key(ApiKeyKind kind) {
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("channel " + TestData.nextSequence());
        request.setKind(kind);
        request.setFolderGrants(List.of(folder.getId() + ":WRITE"));
        return apiKeyService.create(request, owner.getId());
    }

    private void limit(UploadChannel channel) {
        limits.save(new UploadChannelLimit(channel, LIMIT));
    }

    private static byte[] text(int size) {
        return "x".repeat(size).getBytes(StandardCharsets.US_ASCII);
    }

    // ---------------------------------------------------------------- each way in

    @Test
    @DisplayName("v1: a 413 naming the limit; v2 still takes the file")
    void v1() throws Exception {
        limit(UploadChannel.API_V1);
        v1("at.txt", LIMIT).andExpect(status().isOk());
        v1("above.txt", LIMIT + 1).andExpect(status().isContentTooLarge())
                .andExpect(jsonPath("$.title").value("UploadTooLarge"))
                .andExpect(jsonPath("$.detail").value(containsString("8 KB")));
        assertThat(stored("above")).isZero();
        v2("above.txt", LIMIT + 1).andExpect(status().isCreated());
    }

    private ResultActions v1(String name, int size) throws Exception {
        return mockMvc.perform(multipart("/api/v1/files")
                .file(new MockMultipartFile("multipartFile", name, "text/plain", text(size)))
                .param("description", "x").param("folderId", String.valueOf(folder.getId()))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + credential).accept(MediaType.APPLICATION_JSON));
    }

    @Test
    @DisplayName("v2: a new file and a new version, with the length said and without")
    void v2() throws Exception {
        limit(UploadChannel.API_V2);
        v2("a.txt", LIMIT).andExpect(status().isCreated());
        v2("a.txt", LIMIT + 1).andExpect(status().isContentTooLarge());
        v2("b.txt", LIMIT + 1).andExpect(status().isContentTooLarge());
        assertThat(revisions("a")).isEqualTo(1);
        assertThat(stored("b")).isZero();

        URI address = URI.create("http://localhost:" + port + "/api/v2/" + bucket + "/chunked/chunked.txt");
        assertThat(chunked(address, "Bearer " + credential, LIMIT + 1)).isEqualTo(413);
        assertThat(stored("chunked")).isZero();
        assertThat(chunked(address, "Bearer " + credential, LIMIT)).isEqualTo(201);
        v1("c.txt", LIMIT + 1).andExpect(status().isOk());
    }

    private ResultActions v2(String name, int size) throws Exception {
        return mockMvc.perform(put("/api/v2/" + bucket + "/" + title(name) + "/" + name).content(text(size)).contentType(MediaType.TEXT_PLAIN)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + credential));
    }

    private static String title(String name) {
        return name.substring(0, name.indexOf('.'));
    }

    /** A body whose length is not declared. */
    private static int chunked(URI address, String authorization, int size) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(address).header("Authorization", authorization)
                    .header("Content-Type", "text/plain")
                    .PUT(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(text(size)))).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    @Test
    @DisplayName("the drive: a new file, a new version, a copy and an Office save, with the length said and without")
    void drive() throws Exception {
        limit(UploadChannel.DAV);
        dav("PUT", "a.txt", null, LIMIT).andExpect(status().isCreated());
        dav("PUT", "a.txt", null, LIMIT + 1).andExpect(status().isContentTooLarge());
        dav("PUT", "b.txt", null, LIMIT + 1).andExpect(status().isContentTooLarge());
        dav("PUT", "~WRL0001.tmp", null, LIMIT + 1).andExpect(status().isContentTooLarge());
        assertThat(revisions("a")).isEqualTo(1);

        URI address = URI.create("http://localhost:" + port + "/dav/" + bucket + "/chunked.txt");
        String basic = "Basic " + Base64.getEncoder().encodeToString((owner.getUsername() + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        assertThat(chunked(address, basic, LIMIT + 1)).isEqualTo(413);
        assertThat(stored("chunked")).isZero();

        // One stored another way, larger than the drive takes: it is not copied there - but Office may back it
        // up, which is no upload, and save it smaller.
        v2("large.txt", LIMIT + 1).andExpect(status().isCreated());
        dav("COPY", "large.txt", "copy.txt", 0).andExpect(status().isContentTooLarge());
        dav("MOVE", "large.txt", "~WRL0002.tmp", 0).andExpect(status().isCreated());
        dav("PUT", "~WRL0003.tmp", null, LIMIT).andExpect(status().isCreated());
        dav("MOVE", "~WRL0003.tmp", "large.txt", 0).andExpect(status().isNoContent());
        assertThat(revisions("large")).isEqualTo(2);
        dav("MOVE", "~WRL0002.tmp", "large.txt", 0).andExpect(status().isContentTooLarge());
        assertThat(revisions("large")).isEqualTo(2);
    }

    private ResultActions dav(String method, String name, String destination, int size) throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .request(method, URI.create("/dav/" + bucket + "/" + name))
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                        .httpBasic(owner.getUsername(), PASSWORD));
        if (destination != null) {
            request.header("Destination", "/dav/" + bucket + "/" + destination).header("Overwrite", "T");
        } else {
            request.content(text(size)).contentType(MediaType.TEXT_PLAIN);
        }
        return mockMvc.perform(request);
    }

    @Test
    @DisplayName("S3: an object, and a multipart upload's parts together - also when the limit came after it began")
    void s3() {
        limit(UploadChannel.S3);
        ApiKeyCreatedDTO key = key(ApiKeyKind.S3);
        String name = bucket.toLowerCase(java.util.Locale.ROOT);
        try (S3Client s3 = S3Client.builder()
                .endpointOverride(URI.create("http://localhost:" + port + S3Controller.MOUNT))
                .region(Region.US_EAST_1).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(key.keyId(), key.credential())))
                .build()) {
            s3.putObject(r -> r.bucket(name).key("a.txt"), RequestBody.fromBytes(text(LIMIT)));
            assertTooLarge(() -> s3.putObject(r -> r.bucket(name).key("b.txt"), RequestBody.fromBytes(text(LIMIT + 1))));

            String upload = s3.createMultipartUpload(r -> r.bucket(name).key("parts.txt")).uploadId();
            String one = part(s3, name, "parts.txt", upload, 1, LIMIT - 10);
            assertTooLarge(() -> part(s3, name, "parts.txt", upload, 2, 11));
            String two = part(s3, name, "parts.txt", upload, 2, 10);
            complete(s3, name, "parts.txt", upload, one, two);
            assertThat(s3.headObject(r -> r.bucket(name).key("parts.txt")).contentLength()).isEqualTo(LIMIT);

            limits.deleteAll();
            String early = s3.createMultipartUpload(r -> r.bucket(name).key("early.txt")).uploadId();
            String first = part(s3, name, "early.txt", early, 1, LIMIT);
            String second = part(s3, name, "early.txt", early, 2, 1);
            limit(UploadChannel.S3);
            assertTooLarge(() -> complete(s3, name, "early.txt", early, first, second));
        }
        assertThat(stored("b") + stored("early")).isZero();
    }

    private static String part(S3Client s3, String bucket, String key, String upload, int number, int size) {
        return s3.uploadPart(r -> r.bucket(bucket).key(key).uploadId(upload).partNumber(number),
                RequestBody.fromBytes(text(size))).eTag();
    }

    private static void complete(S3Client s3, String bucket, String key, String upload, String one, String two) {
        s3.completeMultipartUpload(r -> r.bucket(bucket).key(key).uploadId(upload).multipartUpload(m -> m.parts(
                CompletedPart.builder().partNumber(1).eTag(one).build(), CompletedPart.builder().partNumber(2).eTag(two).build())));
    }

    private static void assertTooLarge(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(S3Exception.class,
                e -> assertThat(e.awsErrorDetails().errorCode()).isEqualTo("EntityTooLarge"));
    }

    @Test
    @DisplayName("the pages: the form says the limit, and refuses a file above it in Persian")
    void pages() throws Exception {
        limits.save(new UploadChannelLimit(UploadChannel.WEB, MB));
        mockMvc.perform(get("/files/create").with(user(admin())).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("txt ≤ 1 MB")));

        limits.deleteAll();
        limit(UploadChannel.WEB);
        form("at.txt", LIMIT).andExpect(content().string(containsString("ذخیره شد")));
        form("above.txt", LIMIT + 1).andExpect(content().string(containsString("حداکثر مجاز برای .txt")));
        assertThat(stored("at")).isEqualTo(1);
        assertThat(stored("above")).isZero();
        v2("above.txt", LIMIT + 1).andExpect(status().isCreated());
    }

    private ResultActions form(String name, int size) throws Exception {
        return mockMvc.perform(multipart("/files").file(new MockMultipartFile("multipartFile", name, "text/plain", text(size)))
                .param("description", "x").param("fileName", name).param("folderId", String.valueOf(folder.getId()))
                .with(user(admin())).with(csrf()).accept(MediaType.TEXT_HTML)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("the IMS: what a person uploads is held to it, what the IMS makes is not")
    void ims() {
        limit(UploadChannel.DOC_CONTROL);
        int root = settings.createAndSelectDocControlRootFolder("ImsChannel" + TestData.nextSequence(), owner.getId());
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("POST", "/document-control/documents")));
        String name = "n" + TestData.nextSequence();

        imsDocuments.requireUploadSize("a.txt", LIMIT);
        assertThatThrownBy(() -> imsDocuments.requireUploadSize("a.txt", LIMIT + 1)).hasMessageContaining("limit");
        imsDocuments.storeUploadedFile(root, name + "-1.txt", "text/plain", DocControlContent.of(text(LIMIT)), "x", owner.getId());
        assertThatThrownBy(() -> imsDocuments.storeUploadedFile(root, name + "-2.txt", "text/plain", DocControlContent.of(text(LIMIT + 1)), "x", owner.getId()))
                .hasMessageContaining("limit");
        assertThatThrownBy(() -> imsDocuments.storeNewDraft(root, name + "-3.txt", "text/plain", DocControlContent.of(text(LIMIT + 1)), "x", owner.getId()))
                .hasMessageContaining("limit");
        imsDocuments.storeGeneratedFile(root, name + "-4.txt", "text/plain", text(LIMIT + 1), "x", owner.getId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_info WHERE file_name LIKE ?", Integer.class, name + "%")).isEqualTo(2);
    }

    // ---------------------------------------------------------------- what bounds what

    @Test
    @DisplayName("the smallest holds: the channel's, the server's cap, or the policy's for the kind")
    void theSmallest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("PUT", "/s3/a/b")));
        assertThat(uploadPolicyService.effectiveLimitsFor(owner.getId())).containsEntry("txt", 3 * MB);
        assertThat(uploadPolicyService.largestBodyBytes()).isEqualTo(3 * MB);

        limits.save(new UploadChannelLimit(UploadChannel.S3, 500 * MB));
        assertThat(uploadPolicyService.largestBodyBytes()).as("above the server's cap it says nothing").isEqualTo(3 * MB);

        limits.save(new UploadChannelLimit(UploadChannel.S3, 2 * MB));
        assertThat(uploadPolicyService.effectiveLimitsFor(owner.getId())).as("an administrator's").containsEntry("txt", 2 * MB);

        User person = userRepository.save(TestData.user());
        uploadPolicyService.saveGlobal(Map.of("pdf", 1L, "txt", 3L), owner.getId());
        assertThat(uploadPolicyService.effectiveLimitsFor(person.getId()))
                .containsOnly(Map.entry("pdf", MB), Map.entry("txt", 2 * MB));
    }

    // ---------------------------------------------------------------- the settings page

    @Test
    @DisplayName("the page saves the limits, clears an emptied one, says which holds and records the change")
    void thePage() throws Exception {
        save(Map.of("limit[S3]", "2", "limit[DAV]", "3", "limit[WEB]", "")).andExpect(content().string(containsString("success_message")));
        assertThat(limits.findAll()).extracting(UploadChannelLimit::getChannel, UploadChannelLimit::getMaxSizeBytes)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple(UploadChannel.S3, 2 * MB),
                        org.assertj.core.groups.Tuple.tuple(UploadChannel.DAV, 3 * MB));
        assertThat(uploadPolicyService.channelRows()).filteredOn(UploadPolicyService.ChannelRow::own)
                .extracting(UploadPolicyService.ChannelRow::channel).as("3 MB is the server's own").containsExactly(UploadChannel.S3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM action_history WHERE user_id = ? AND description LIKE '%S3:2%'",
                Integer.class, owner.getId())).isEqualTo(1);

        save(Map.of("limit[S3]", "", "limit[DAV]", "1"));
        assertThat(limits.findAll()).extracting(UploadChannelLimit::getChannel).containsExactly(UploadChannel.DAV);
    }

    @Test
    @DisplayName("a limit above the server's cap, none at all or no channel changes nothing; saving needs the permission")
    void refused() throws Exception {
        limit(UploadChannel.S3);
        for (Map<String, String> form : List.of(Map.of("limit[S3]", "4"), Map.of("limit[S3]", "0"),
                Map.of("limit[S3]", "many"), Map.of("limit[FTP]", "1"))) {
            save(form).andExpect(content().string(containsString("warning_message")));
            assertThat(limits.findAll()).extracting(UploadChannelLimit::getMaxSizeBytes).containsExactly((long) LIMIT);
        }
        UserDetailsImpl reader = admin();
        reader.setPermissions(List.of(PermissionEnum.UPLOAD_POLICY_PAGE));
        mockMvc.perform(post("/settings/upload/channels").param("limit[S3]", "1").with(user(reader)).with(csrf()))
                .andExpect(status().isForbidden());
    }

    private ResultActions save(Map<String, String> form) throws Exception {
        var request = post("/settings/upload/channels").with(user(admin())).with(csrf()).accept(MediaType.TEXT_HTML);
        form.forEach(request::param);
        return mockMvc.perform(request).andExpect(status().isOk());
    }

    // ---------------------------------------------------------------- helpers

    private UserDetailsImpl admin() {
        UserDetailsImpl admin = new UserDetailsImpl();
        admin.setId(owner.getId());
        admin.setUsername(owner.getUsername());
        admin.setPassword("irrelevant");
        admin.setEnabled(1);
        admin.setState(0);
        admin.setLoginType(0);
        admin.setPermissions(List.of(PermissionEnum.ADMIN));
        return admin;
    }

    private int stored(String name) {
        return jdbc.queryForObject("SELECT count(*) FROM file_info WHERE folder_id = ? AND file_name = ?", Integer.class, folder.getId(), name);
    }

    private int revisions(String name) {
        return jdbc.queryForObject("SELECT count(*) FROM file_details d JOIN file_info i ON i.id = d.file_info_id"
                + " WHERE i.folder_id = ? AND i.file_name = ?", Integer.class, folder.getId(), name);
    }
}

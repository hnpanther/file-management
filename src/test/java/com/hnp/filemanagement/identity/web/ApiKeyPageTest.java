package com.hnp.filemanagement.identity.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.identity.domain.ApiKey;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.PermissionGroup;
import com.hnp.filemanagement.identity.persistence.ApiKeyRepository;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The API key screens and the credential they issue (roadmap 9.2).
 *
 * <p>The half worth having a test for is the credential: it is shown on exactly one render, and if a
 * later change made the list page carry it too, nothing else in the build would notice.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ApiKeyPageTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ApiKeyService apiKeyService;
    @Autowired
    private ApiKeyRepository apiKeyRepository;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private FolderRepository folderRepository;

    private int principalId;
    private int rootFolderId;

    @BeforeEach
    void setUp() {
        principalId = userRepository.save(TestData.user()).getId();
        rootFolderId = folderRepository.findRoots().getFirst().getId();
    }

    private UserDetailsImpl principal(PermissionEnum... permissions) {
        UserDetailsImpl userDetails = new UserDetailsImpl();
        userDetails.setId(principalId);
        userDetails.setUsername("tester");
        userDetails.setPassword("irrelevant");
        userDetails.setEnabled(1);
        userDetails.setState(0);
        userDetails.setLoginType(0);
        userDetails.setPermissions(List.of(permissions));
        return userDetails;
    }

    // ---------------------------------------------------------------- the screens

    @Test
    void anonymousVisitorsAreSentToLogin() throws Exception {
        mockMvc.perform(get("/api-keys").accept(MediaType.TEXT_HTML))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void thePermissionIsRequired() throws Exception {
        mockMvc.perform(get("/api-keys")
                        .with(user(principal(PermissionEnum.GET_ALL_ROLE_PAGE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isForbidden());
    }

    @Test
    void theListRendersForSomeoneWithThePermission() throws Exception {
        mockMvc.perform(get("/api-keys")
                        .with(user(principal(PermissionEnum.GET_ALL_API_KEY_PAGE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("dir=\"rtl\"")));
    }

    @Test
    @DisplayName("the create form offers the same three-state folder control as the role page")
    void theCreateFormRendersTheFolderTree() throws Exception {
        mockMvc.perform(get("/api-keys/create")
                        .with(user(principal(PermissionEnum.ADMIN)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("folder-grant-tree")))
                .andExpect(content().string(Matchers.containsString("name=\"folderGrants\"")))
                .andExpect(content().string(Matchers.containsString("value=\"" + rootFolderId + ":WRITE\"")));
    }

    @Test
    @DisplayName("creating a key shows the credential once, on that render and no other")
    void theCredentialIsShownExactlyOnce() throws Exception {
        String created = mockMvc.perform(post("/api-keys")
                        .param("title", "nightly import")
                        .param("description", "pulls documents every night")
                        .param("folderGrants", rootFolderId + ":READ")
                        .with(user(principal(PermissionEnum.ADMIN)))
                        .with(csrf())
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("fmk_")))
                .andReturn().getResponse().getContentAsString();

        String credential = created.substring(created.indexOf("fmk_"));
        credential = credential.substring(0, credential.indexOf('<'));

        mockMvc.perform(get("/api-keys")
                        .with(user(principal(PermissionEnum.GET_ALL_API_KEY_PAGE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.not(Matchers.containsString(credential))));
    }

    @Test
    @DisplayName("revoking from the list burns the key")
    void revokingFromTheListWorks() throws Exception {
        int id = apiKeyService.create(request("to be revoked"), principalId).id();

        mockMvc.perform(post("/api-keys/{id}/revoke", id)
                        .with(user(principal(PermissionEnum.REVOKE_API_KEY)))
                        .with(csrf())
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk());

        assertThat(apiKeyRepository.findById(id).orElseThrow().getRevokedAt()).isNotNull();
    }

    @Test
    @DisplayName("a key is made, changed, renewed, replaced and switched on by an administrator only; whoever looks after keys stops one (issue 154)")
    void whoeverLooksAfterKeysOnlyStopsThem() throws Exception {
        PermissionEnum[] keysAdmin = PermissionGroup.API_KEYS_ADMIN.members().toArray(PermissionEnum[]::new);
        int id = apiKeyService.create(request("kept"), principalId).id();
        int burned = apiKeyService.create(request("burned"), principalId).id();
        apiKeyService.revoke(burned, principalId);
        long keys = apiKeyRepository.count();

        for (var attempt : List.of(
                post("/api-keys").param("title", "mine").param("folderGrants", rootFolderId + ":WRITE"),
                post("/api-keys/{id}", id).param("title", "mine").param("folderGrants", rootFolderId + ":WRITE"),
                post("/api-keys/{id}/renew", id), post("/api-keys/{id}/reissue", burned), get("/api-keys/create"))) {
            mockMvc.perform(attempt.with(user(principal(keysAdmin))).with(csrf()).accept(MediaType.TEXT_HTML)).andExpect(status().isForbidden());
        }
        assertThat(apiKeyRepository.count()).isEqualTo(keys);
        assertThat(apiKeyService.getByIdWithGrants(id).getFolderGrants()).isEmpty();

        // Stopped by them, and opened again only by an administrator.
        mockMvc.perform(post("/api-keys/{id}/revoke", id).param("enabled", "0").with(user(principal(keysAdmin))).with(csrf())).andExpect(status().isOk());
        assertThat(apiKeyRepository.findById(id).orElseThrow().getEnabled()).isZero();
        mockMvc.perform(post("/api-keys/{id}/revoke", id).param("enabled", "1").with(user(principal(keysAdmin))).with(csrf())).andExpect(status().isForbidden());
        assertThat(apiKeyRepository.findById(id).orElseThrow().getEnabled()).isZero();
        mockMvc.perform(post("/api-keys/{id}/revoke", id).param("enabled", "1").with(user(principal(PermissionEnum.ADMIN))).with(csrf())).andExpect(status().isOk());
        assertThat(apiKeyRepository.findById(id).orElseThrow().getEnabled()).isOne();

        String list = mockMvc.perform(get("/api-keys").with(user(principal(keysAdmin))).accept(MediaType.TEXT_HTML))
                .andReturn().getResponse().getContentAsString();
        assertThat(list).contains("/revoke").doesNotContain("/renew\"").doesNotContain("/reissue\"").doesNotContain("href=\"/api-keys/create\"");
        assertThat(mockMvc.perform(get("/api-keys/{id}", id).with(user(principal(keysAdmin))).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).doesNotContainPattern("btn btn-primary\"[^>]*type=\"submit|type=\"submit\" class=\"btn btn-primary");
    }

    // ---------------------------------------------------------------- the credential in use

    @Test
    @DisplayName("a key authenticates against the API chain, and proves itself on the health probe")
    void aKeyCanAuthenticate() throws Exception {
        String credential = apiKeyService.create(request("prober"), principalId).credential();

        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + credential))
                .andExpect(status().isOk());
    }

    /**
     * A refused key is answered by the chain's own entry point, exactly as no credential is - the
     * filter writes nothing itself.
     */
    @Test
    @DisplayName("a wrong key is refused the same way no key is: 401 and a Bearer challenge, no redirect")
    void aBadCredentialIsRefusedTheSameWayAsNone() throws Exception {
        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer fmk_deadbeef_nope"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, Matchers.startsWith("Bearer")))
                .andExpect(header().doesNotExist("Location"));

        mockMvc.perform(get("/api/v1/files/health-test"))
                .andExpect(status().isUnauthorized());
    }

    /**
     * A key holds its own authorities, not its creator's. Nothing about the person who made it can
     * widen what it reaches — which is the whole reason a key exists rather than a shared password.
     * The v1 <em>file</em> operations it does hold (since 1.2.0), scoped to its grants like v2 -
     * {@code FileApiByIdTest} and {@code ApiKeyScopeWithFlagOffTest} - but nothing else of the
     * account's set: the taxonomy and user endpoints stay closed to it.
     */
    @Test
    @DisplayName("a key does not inherit the creator's permissions beyond the file operations")
    void aKeyCannotReachTheRestOfTheApi() throws Exception {
        String credential = apiKeyService.create(request("limited"), principalId).credential();

        // The browser chain does not know a Bearer credential at all: a key is not a session, and
        // the pages and their resource endpoints are sent to the login page like any anonymous call.
        mockMvc.perform(get("/resource/files/tree")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + credential))
                .andExpect(status().is3xxRedirection());
        // A file operation it may attempt; with no grant it reaches no folder, so nothing is found.
        mockMvc.perform(get("/api/v1/files/file-info/{f}/file-details/{d}/download",
                        "3f2b1c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d", "3f2b1c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5e")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + credential))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("a revoked key stops being accepted by the chain, not just by the service")
    void aRevokedKeyIsRefusedByTheFilter() throws Exception {
        var created = apiKeyService.create(request("burned"), principalId);

        apiKeyService.revoke(created.id(), principalId);

        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + created.credential()))
                .andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- S3 keys (roadmap 9.10-9.11)

    @Test
    @DisplayName("an S3 key from the form: its two values shown apart, its capabilities kept, its kind in the list")
    void anS3KeyFromTheForm() throws Exception {
        String title = "erp s3 " + TestData.nextSequence();
        String page = mockMvc.perform(post("/api-keys")
                        .param("title", title)
                        .param("kind", "S3")
                        .param("mayCreateFolders", "true")
                        .param("folderGrants", rootFolderId + ":WRITE")
                        .with(user(principal(PermissionEnum.ADMIN)))
                        .with(csrf())
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("Secret Access Key")))
                .andExpect(content().string(Matchers.not(Matchers.containsString("Bearer fmk_"))))
                .andReturn().getResponse().getContentAsString();

        ApiKey key = apiKeyRepository.findAll().stream().filter(k -> k.getTitle().equals(title)).findFirst().orElseThrow();
        assertThat(key.getKind()).isEqualTo(ApiKeyKind.S3);
        assertThat(key.isMayCreateFolders()).isTrue();
        assertThat(key.isMayDeleteFiles()).isFalse();
        assertThat(page).contains(key.getKeyId());
        String secret = apiKeyService.s3Credential(key.getKeyId()).orElseThrow().secret();
        assertThat(page).contains(secret);
        assertThat(key.getSecretEncrypted()).doesNotContain(secret);

        mockMvc.perform(get("/api-keys")
                        .with(user(principal(PermissionEnum.GET_ALL_API_KEY_PAGE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(content().string(Matchers.not(Matchers.containsString(secret))))
                .andExpect(content().string(Matchers.containsString("سازگار با S3")));
    }

    @Test
    @DisplayName("editing an S3 key changes its capabilities, never its kind; a V1 key takes none")
    void editingCapabilities() throws Exception {
        ApiKeyDTO s3Request = request("s3 edit");
        s3Request.setKind(ApiKeyKind.S3);
        s3Request.setMayDeleteFiles(true);
        int s3Id = apiKeyService.create(s3Request, principalId).id();
        int v1Id = apiKeyService.create(request("v1 edit"), principalId).id();

        for (int id : new int[]{s3Id, v1Id}) {
            mockMvc.perform(post("/api-keys/{id}", id)
                            .param("title", "edited " + id)
                            .param("kind", id == s3Id ? "V1" : "S3")
                            .param("mayCreateFolders", "true")
                            .with(user(principal(PermissionEnum.ADMIN)))
                            .with(csrf())
                            .accept(MediaType.TEXT_HTML))
                    .andExpect(status().isOk());
        }

        ApiKey s3 = apiKeyRepository.findById(s3Id).orElseThrow();
        assertThat(s3.getKind()).isEqualTo(ApiKeyKind.S3);
        assertThat(s3.isMayCreateFolders()).isTrue();
        assertThat(s3.isMayDeleteFiles()).as("unchecked on the form").isFalse();
        ApiKey v1 = apiKeyRepository.findById(v1Id).orElseThrow();
        assertThat(v1.getKind()).isEqualTo(ApiKeyKind.V1);
        assertThat(v1.isMayCreateFolders()).isFalse();
    }

    @Test
    @DisplayName("an S3 key is never a bearer on v1, though its secret is right")
    void anS3KeyIsNoBearer() throws Exception {
        ApiKeyDTO s3Request = request("s3 bearer");
        s3Request.setKind(ApiKeyKind.S3);
        var created = apiKeyService.create(s3Request, principalId);

        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer fmk_" + created.keyId() + "_" + created.credential()))
                .andExpect(status().isUnauthorized());
    }

    // ---------------------------------------------------------------- renewing and replacing (roadmap 9.11)

    @Test
    @DisplayName("an expired key reads as expired, is renewed from the list behind its permission, and works again with its secret")
    void renewingFromTheList() throws Exception {
        ApiKeyDTO expiring = request("expiring");
        expiring.setExpiresAt(java.time.LocalDate.now().plusDays(5));
        var created = apiKeyService.create(expiring, principalId);
        apiKeyRepository.flush();
        jdbcTemplate.update("UPDATE api_key SET expires_at = now() - interval '1 hour' WHERE id = ?", created.id());

        mockMvc.perform(get("/api-keys").with(user(principal(PermissionEnum.GET_ALL_API_KEY_PAGE))).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(Matchers.containsString("منقضی‌شده")));

        String newDate = java.time.LocalDate.now().plusDays(40).toString();
        mockMvc.perform(post("/api-keys/{id}/renew", created.id()).param("expiresAt", newDate)
                        .with(user(principal(PermissionEnum.GET_ALL_API_KEY_PAGE))).with(csrf()).accept(MediaType.TEXT_HTML))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api-keys/{id}/renew", created.id()).param("expiresAt", newDate)
                        .with(user(principal(PermissionEnum.ADMIN))).with(csrf()).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("کلید تمدید شد")));

        mockMvc.perform(get("/api/v1/files/health-test").header(HttpHeaders.AUTHORIZATION, "Bearer " + created.credential()))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("a revoked key's replacement is made behind its permission and its secret shown on that render only")
    void reissuingFromTheList() throws Exception {
        var old = apiKeyService.create(request("to replace"), principalId);
        apiKeyService.revoke(old.id(), principalId);

        mockMvc.perform(post("/api-keys/{id}/reissue", old.id()).with(user(principal(PermissionEnum.REVOKE_API_KEY)))
                        .with(csrf()).accept(MediaType.TEXT_HTML))
                .andExpect(status().isForbidden());

        String page = mockMvc.perform(post("/api-keys/{id}/reissue", old.id())
                        .with(user(principal(PermissionEnum.ADMIN))).with(csrf()).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("fmk_")))
                .andReturn().getResponse().getContentAsString();
        String credential = page.substring(page.indexOf("fmk_"));
        credential = credential.substring(0, credential.indexOf('<'));

        mockMvc.perform(get("/api/v1/files/health-test").header(HttpHeaders.AUTHORIZATION, "Bearer " + credential))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api-keys").with(user(principal(PermissionEnum.GET_ALL_API_KEY_PAGE))).accept(MediaType.TEXT_HTML))
                .andExpect(content().string(Matchers.not(Matchers.containsString(credential))))
                .andExpect(content().string(Matchers.containsString("جایگزین‌شده با کلید")));

        // A second replacement is refused, and said so on the page.
        mockMvc.perform(post("/api-keys/{id}/reissue", old.id())
                        .with(user(principal(PermissionEnum.ADMIN))).with(csrf()).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("پیش‌تر کلید جایگزین ساخته شده است")));
    }

    private ApiKeyDTO request(String title) {
        ApiKeyDTO dto = new ApiKeyDTO();
        dto.setTitle(title + TestData.nextSequence());
        dto.setFolderGrants(List.of());
        return dto;
    }
}

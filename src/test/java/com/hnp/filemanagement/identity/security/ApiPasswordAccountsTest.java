package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.UserFolderGrant;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * An integration written for 2.19.0 - Oracle APEX with the shared account's name and password - after the upgrade, its account
 * named in {@code filemanagement.api.password-accounts}: the same requests, the same answers.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"filemanagement.api.password-accounts=apex_client, Other_Client", "filemanagement.folder-access.enabled=true"})
class ApiPasswordAccountsTest extends DatabaseSupport {

    private static final String PASSWORD = "Shared-Account-Password-1";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private FolderRepository folders;
    @Autowired private TagGroupRepository tagGroups;
    @Autowired private FileInfoRepository files;
    @Autowired private BCryptPasswordEncoder encoder;
    @Autowired private EntityManager entityManager;

    private int folderId;

    @BeforeEach
    void setUp() {
        Role role = new Role();
        role.setRoleName("INTEGRATION_" + TestData.nextSequence());
        // What the shared account holds on 2.19.0: nothing that came after it.
        for (PermissionEnum each : List.of(PermissionEnum.API_HEALTH_TEST, PermissionEnum.API_SAVE_NEW_FILE,
                PermissionEnum.API_DOWNLOAD_FILE, PermissionEnum.API_DELETE_FILE_DETAILS)) {
            role.getPermissions().add(permissions.findByPermissionName(each).orElseGet(() -> permissions.save(TestData.permission(each))));
        }
        roles.save(role);
        User owner = users.save(TestData.user());
        folderId = FolderFixture.chain(folders, tagGroups, owner).tagId();
        for (String name : List.of("Apex_Client", "somebody_else")) {
            User account = TestData.user();
            account.setUsername(name);
            account.setPassword(encoder.encode(PASSWORD));
            account.setLoginType(1);
            account.setEnabled(1);
            account.getRoles().add(role);
            account = users.save(account);
            account.replaceFolderGrants(List.of(new UserFolderGrant(account, folders.findById(folderId).orElseThrow(), FolderPermission.WRITE)));
            users.save(account);
        }
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("the shared account goes on: the probe, a private and a public upload, a download and a delete, as on 2.19.0")
    void theSharedAccountGoesOn() throws Exception {
        mockMvc.perform(get("/api/v1/files/health-test").with(httpBasic("apex_client", PASSWORD))).andExpect(status().isOk())
                .andExpect(content().string("hello from endpoint"));
        for (String publicFile : List.of("0", "1")) {
            String name = "letter" + publicFile;
            String body = mockMvc.perform(multipart("/api/v1/files")
                            .file(new MockMultipartFile("multipartFile", name + ".pdf", "application/octet-stream", TestData.bytesFor("a.pdf")))
                            .param("description", "from APEX").param("folderId", String.valueOf(folderId)).param("public-file", publicFile)
                            .with(httpBasic("apex_client", PASSWORD)).accept(MediaType.APPLICATION_JSON))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.fileId").isNumber()).andExpect(jsonPath("$.fileExternalId").isString())
                    .andReturn().getResponse().getContentAsString();
            assertThat(files.findByFolderIdAndFileName(folderId, name).orElseThrow().getState()).isEqualTo("1".equals(publicFile) ? 0 : -1);
            String revision = JsonPath.read(body, "$.fileDetailsExternalId");
            mockMvc.perform(get("/api/v1/files/file-details/{id}/download", revision).with(httpBasic("apex_client", PASSWORD)))
                    .andExpect(status().isOk()).andExpect(content().bytes(TestData.bytesFor("a.pdf")));
            mockMvc.perform(delete("/api/v1/files/file-details/{id}", revision).with(httpBasic("apex_client", PASSWORD))
                    .accept(MediaType.APPLICATION_JSON)).andExpect(status().isOk()).andExpect(jsonPath("$.outcome").value("DELETED"));
        }
    }

    @Test
    @DisplayName("nobody else: another account's right password is a 401 as a wrong one is, never a redirect; a new password to be chosen first is refused")
    void nobodyElse() throws Exception {
        mockMvc.perform(get("/api/v1/files/health-test").with(httpBasic("somebody_else", PASSWORD))).andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, startsWith("Basic")));
        mockMvc.perform(get("/api/v1/files/health-test").with(httpBasic("apex_client", "wrong"))).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/files/health-test")).andExpect(status().isUnauthorized());
        User account = users.findByUsernameIgnoreCase("apex_client").orElseThrow();
        account.setMustChangePassword(true);
        users.save(account);
        entityManager.flush();
        entityManager.clear();
        mockMvc.perform(get("/api/v1/files/health-test").with(httpBasic("apex_client", PASSWORD)).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }
}

package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileLockService;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web & REST contract tests for file check-out / check-in locking (roadmap 13.4).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class FileLockWebTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private FileService fileService;
    @Autowired
    private FileLockService fileLockService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;

    private User alice;
    private User bob;
    private User admin;
    private FileDetailsDTO file;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));

        alice = createAdminUser(adminRole, "webalice" + TestData.nextSequence());
        bob = createAdminUser(adminRole, "webbob" + TestData.nextSequence());
        admin = createAdminUser(adminRole, "webadmin" + TestData.nextSequence());

        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, admin).subCategory();
        Folder folder = FolderFixture.tag(folderRepository, sub, admin, "weblocks" + TestData.nextSequence());

        FileInfoDTO upload = new FileInfoDTO();
        upload.setFolderId(folder.getId());
        upload.setDescription("web lock file");
        upload.setMultipartFile(new MockMultipartFile("multipartFile", "spec.txt", "text/plain",
                "specification v1".getBytes(StandardCharsets.UTF_8)));
        file = fileService.createNewFile(upload, alice.getId(), FileService.PRIVATE);
    }

    @Test
    @DisplayName("REST check-out, 409 conflict on locked writes, UI banner, and permission-gated force unlock")
    void endToEndLockingAndPermissions() throws Exception {
        int fileId = file.getFileInfoId();

        // Without CHECK_OUT_FILE permission -> 403
        mockMvc.perform(post("/resource/files/file-info/{id}/lock", fileId)
                        .with(user(principal(alice, PermissionEnum.FILE_INFO_PAGE)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"durationHours\": 4}"))
                .andExpect(status().isForbidden());

        // Alice checks out the file -> 200 with lockToken
        mockMvc.perform(post("/resource/files/file-info/{id}/lock", fileId)
                        .with(user(principal(alice, PermissionEnum.CHECK_OUT_FILE)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"durationHours\": 12, \"reason\": \"editing section 2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locked").value(true))
                .andExpect(jsonPath("$.heldByCurrentUser").value(true))
                .andExpect(jsonPath("$.lockToken").isNotEmpty());

        // Bob attempting to check out or edit description receives 409 Conflict with Persian detail
        mockMvc.perform(post("/resource/files/file-info/{id}/lock", fileId)
                        .with(user(principal(bob, PermissionEnum.CHECK_OUT_FILE)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"durationHours\": 4}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", containsString(alice.getUsername())));

        mockMvc.perform(put("/resource/files/file-info/{id}", fileId)
                        .with(user(principal(bob, PermissionEnum.REST_UPDATE_FILE_INFO_DESCRIPTION)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"description\": \"blocked\"}"))
                .andExpect(status().isConflict());

        // File page shows locked banner to Bob, WITHOUT force-unlock button when Bob lacks FORCE_UNLOCK_FILE
        mockMvc.perform(get("/files/file-info/{id}", fileId)
                        .with(user(principal(bob, PermissionEnum.FILE_INFO_PAGE, PermissionEnum.CHECK_OUT_FILE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"file-locked-banner\"")))
                .andExpect(content().string(not(containsString("id=\"btn-force-unlock\""))));

        // Bob cannot force-unlock without FORCE_UNLOCK_FILE -> 403
        mockMvc.perform(post("/resource/files/file-info/{id}/lock/force-unlock", fileId)
                        .with(user(principal(bob, PermissionEnum.CHECK_OUT_FILE)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"not allowed\"}"))
                .andExpect(status().isForbidden());

        // Admin (with FORCE_UNLOCK_FILE) sees the button and can force-unlock -> 200
        mockMvc.perform(get("/files/file-info/{id}", fileId)
                        .with(user(principal(admin, PermissionEnum.FILE_INFO_PAGE, PermissionEnum.FORCE_UNLOCK_FILE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"btn-force-unlock\"")));

        mockMvc.perform(post("/resource/files/file-info/{id}/lock/force-unlock", fileId)
                        .with(user(principal(admin, PermissionEnum.FORCE_UNLOCK_FILE)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"holder on vacation\"}"))
                .andExpect(status().isOk());

        // Now unlocked: Bob can check out and then check in via DELETE
        mockMvc.perform(post("/resource/files/file-info/{id}/lock", fileId)
                        .with(user(principal(bob, PermissionEnum.CHECK_OUT_FILE)))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"durationHours\": 4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.heldByCurrentUser").value(true));

        mockMvc.perform(delete("/resource/files/file-info/{id}/lock", fileId)
                        .with(user(principal(bob, PermissionEnum.CHECK_OUT_FILE)))
                        .with(csrf()))
                .andExpect(status().isOk());

        mockMvc.perform(get("/resource/files/file-info/{id}/lock", fileId)
                        .with(user(principal(bob, PermissionEnum.FILE_INFO_PAGE))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locked").value(false));
    }

    @Test
    @DisplayName("new version and new format buttons are disabled for others while locked, but remain active for the lock holder")
    void versionAndFormatButtonsDisabledForOthersWhileLocked() throws Exception {
        int fileId = file.getFileInfoId();
        fileLockService.checkOut(fileId, 8, "drafting v2", alice.getId());

        // Bob (another user with upload & edit permissions) sees disabled buttons and NO active create links
        mockMvc.perform(get("/files/file-info/{id}", fileId)
                        .with(user(principal(bob,
                                PermissionEnum.FILE_INFO_PAGE,
                                PermissionEnum.DOWNLOAD_FILE,
                                PermissionEnum.SAVE_NEW_FILE_DETAILS_PAGE,
                                PermissionEnum.REST_DELETE_FILE_DETAILS,
                                PermissionEnum.EDIT_FILE_METADATA)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"file-locked-banner\"")))
                .andExpect(content().string(not(containsString("/file-details/create?type=version"))))
                .andExpect(content().string(not(containsString("/file-details/create?type=format"))))
                .andExpect(content().string(containsString("/download")))
                .andExpect(content().string(containsString("disabled")));

        // Even if Bob opens the create form URL directly, the submit button is disabled
        mockMvc.perform(get("/files/file-info/{id}/file-details/create", fileId)
                        .param("type", "version")
                        .param("id", String.valueOf(file.getId()))
                        .param("version-number", String.valueOf(file.getVersion()))
                        .with(user(principal(bob, PermissionEnum.SAVE_NEW_FILE_DETAILS_PAGE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"upload-locked-banner\"")))
                .andExpect(content().string(containsString("id=\"btn-submit-new-revision\"")))
                .andExpect(content().string(containsString("disabled=\"disabled\"")));

        // Alice (the lock holder) still has active New Version and New Format links
        mockMvc.perform(get("/files/file-info/{id}", fileId)
                        .with(user(principal(alice,
                                PermissionEnum.FILE_INFO_PAGE,
                                PermissionEnum.DOWNLOAD_FILE,
                                PermissionEnum.SAVE_NEW_FILE_DETAILS_PAGE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/file-details/create?type=version")))
                .andExpect(content().string(containsString("/file-details/create?type=format")));
    }

    private User createAdminUser(Role adminRole, String username) {
        User u = TestData.user();
        u.setUsername(username);
        u.getRoles().add(adminRole);
        return userRepository.save(u);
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

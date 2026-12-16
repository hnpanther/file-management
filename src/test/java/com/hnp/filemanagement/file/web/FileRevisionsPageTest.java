package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Issue 127: a file's revisions on {@code /files/file-info/{id}} are paged newest 20 first with older
 * revisions below, while the current (newest) revision and its metadata stay shown on every page.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class FileRevisionsPageTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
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
    private EntityManager entityManager;

    @Test
    @DisplayName("revisions page shows newest 20 on page 0 and older revisions + pinned current revision on page 1")
    void revisionsArePagedWithCurrentAlwaysShown() throws Exception {
        User admin = TestData.user();
        admin.getRoles().add(roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> roleRepository.save(TestData.role(FixedRole.ADMIN.roleName()))));
        admin = userRepository.save(admin);
        Folder folder = FolderFixture.chain(folderRepository, tagGroupRepository, admin).tag();

        String baseName = "many-revs-" + TestData.nextSequence();
        FileInfoDTO first = new FileInfoDTO();
        first.setDescription("file with many versions");
        first.setFileNameDescription(baseName);
        first.setFolderId(folder.getId());
        first.setMetadata("{\"rev\":\"v1\"}");
        first.setMultipartFile(new MockMultipartFile("file", baseName + ".txt", "text/plain",
                "v1".getBytes(StandardCharsets.UTF_8)));
        FileDetailsDTO v1 = fileService.createNewFile(first, admin.getId(), FileService.PRIVATE);
        int fileId = v1.getFileInfoId();

        // Create 22 more versions (23 revisions total: v1..v23).
        for (int v = 2; v <= 23; v++) {
            FileUploadDTO next = new FileUploadDTO();
            next.setFileId(fileId);
            next.setFileName(baseName);
            next.setFileNameWithoutExtension(baseName);
            next.setVersion(v);
            next.setType("version");
            next.setFileDetailsDescription("v" + v);
            next.setMetadata("{\"rev\":\"v" + v + "\"}");
            next.setMultipartFile(new MockMultipartFile("file", baseName + ".txt", "text/plain",
                    ("content-" + v).getBytes(StandardCharsets.UTF_8)));
            fileService.createNewFileDetails(next, admin.getId());
        }
        entityManager.flush();
        entityManager.clear();

        UserDetailsImpl principal = principalOf(admin);

        // Page 0: newest 20 revisions (v23 down to v4), total badge = 23, link to older page, not pinned separately.
        String page0 = mockMvc.perform(get("/files/file-info/{id}", fileId).with(user(principal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(count(page0, "class=\"revision-card\"")).isEqualTo(20);
        assertThat(page0).contains("id=\"revisions-total\">23<", "id=\"revisions-pager\"", "id=\"revisions-older\"",
                        "revPage=1", "v23")
                .doesNotContain("id=\"current-revision-pinned\"", "id=\"revisions-newer\"");

        // Page 1: 3 older revisions (v3, v2, v1) + 1 pinned current revision (v23) = 4 cards; current metadata still v23.
        String page1 = mockMvc.perform(get("/files/file-info/{id}", fileId).param("revPage", "1").with(user(principal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page1).contains("id=\"current-revision-pinned\"", "id=\"revisions-newer\"", "v23", "revPage=0")
                .doesNotContain("id=\"revisions-older\"");
        assertThat(count(page1, "class=\"revision-card\"")).isEqualTo(4);
    }

    private static int count(String text, String part) {
        int found = 0;
        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part, at + part.length())) {
            found++;
        }
        return found;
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

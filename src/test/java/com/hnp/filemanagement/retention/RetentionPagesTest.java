package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The pages of roadmap 13.5: each behind its permission, each rendered with every message it names. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class RetentionPagesTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private LegalHolds holds;
    @Autowired
    private RetentionRules rules;
    @Autowired
    private FileService fileService;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbc;

    private User person;
    private int adminId;
    private int folderId;
    private int fileId;

    @BeforeEach
    void setUp() {
        person = userRepository.save(TestData.user());
        adminId = person.getId();
        folderId = FolderFixture.chain(folderRepository, tagGroupRepository, person).tagId();
        flushAndClear();
        fileId = file(folderId, "record" + TestData.nextSequence());
    }

    @Test
    @DisplayName("the rules: made, shown, changed, refused with what was typed, and removed - each by its permission")
    void theRules() throws Exception {
        mockMvc.perform(get("/settings/retention").with(as(PermissionEnum.TRASH_PAGE))).andExpect(status().isForbidden());
        mockMvc.perform(post("/settings/retention").with(csrf()).with(as(PermissionEnum.RETENTION_PAGE))).andExpect(status().isForbidden());
        assertThat(page("/settings/retention", PermissionEnum.RETENTION_PAGE)).doesNotContain("retentionRuleForm");

        mockMvc.perform(post("/settings/retention").param("title", "contracts").param("amount", "10").param("unit", "YEARS")
                        .param("folderId", "" + folderId).param("classId", "").with(csrf()).with(as(PermissionEnum.MANAGE_RETENTION_RULES)))
                .andExpect(redirectedUrl("/settings/retention")).andExpect(flash().attributeExists("saved"));
        int id = rules.all().stream().filter(r -> r.title().equals("contracts")).findFirst().orElseThrow().id();
        assertThat(page("/settings/retention", PermissionEnum.RETENTION_PAGE, PermissionEnum.MANAGE_RETENTION_RULES))
                .contains("contracts", "10 سال", "/settings/retention/" + id + "/delete");
        assertThat(page("/settings/retention/" + id, PermissionEnum.RETENTION_PAGE, PermissionEnum.MANAGE_RETENTION_RULES))
                .contains("value=\"contracts\"", "data-initial-id=\"" + folderId + "\"");

        String refused = mockMvc.perform(post("/settings/retention/" + id).param("title", "typed again").param("amount", "x").param("unit", "MONTHS")
                        .param("folderId", "" + folderId).with(csrf()).with(as(PermissionEnum.MANAGE_RETENTION_RULES)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(refused).contains("typed again", "warning_message").doesNotContain("??");
        mockMvc.perform(post("/settings/retention/" + id + "/delete").with(csrf()).with(as(PermissionEnum.MANAGE_RETENTION_RULES)))
                .andExpect(flash().attributeExists("saved"));
        assertThat(rules.all()).noneMatch(r -> r.id() == id);
        mockMvc.perform(get("/settings/retention/" + id).with(as(PermissionEnum.RETENTION_PAGE))).andExpect(flash().attributeExists("refused"));
    }

    @Test
    @DisplayName("a hold: placed, given a folder and - from its page - a file, whose page says so; its delete refused in words; released")
    void aHold() throws Exception {
        mockMvc.perform(post("/settings/retention/holds").with(csrf()).with(as(PermissionEnum.RETENTION_PAGE))).andExpect(status().isForbidden());
        mockMvc.perform(post("/settings/retention/holds").param("title", "case").with(csrf()).with(as(PermissionEnum.MANAGE_LEGAL_HOLDS)))
                .andExpect(flash().attributeExists("refused")).andExpect(flash().attribute("typedTitle", "case"));
        mockMvc.perform(post("/settings/retention/holds").param("title", "case 7").param("reason", "court").with(csrf())
                .with(as(PermissionEnum.MANAGE_LEGAL_HOLDS))).andExpect(flash().attributeExists("saved"));
        int hold = holds.active().getFirst().id();

        mockMvc.perform(post("/files/file-info/{id}/hold", fileId).param("holdId", "" + hold).with(csrf()).with(as(PermissionEnum.FILE_INFO_PAGE)))
                .andExpect(status().isForbidden());
        assertThat(page("/files/file-info/" + fileId, PermissionEnum.FILE_INFO_PAGE)).doesNotContain("file-hold-form", "file-retention");
        assertThat(page("/files/file-info/" + fileId, PermissionEnum.FILE_INFO_PAGE, PermissionEnum.MANAGE_LEGAL_HOLDS)).contains("file-hold-form", "case 7");
        mockMvc.perform(post("/files/file-info/{id}/hold", fileId).param("holdId", "" + hold).with(csrf()).with(as(PermissionEnum.MANAGE_LEGAL_HOLDS)))
                .andExpect(redirectedUrl("/files/file-info/" + fileId)).andExpect(flash().attributeExists("retentionSaved"));
        mockMvc.perform(post("/settings/retention/holds/{id}/folders", hold).param("folderId", "" + folderId).with(csrf())
                .with(as(PermissionEnum.MANAGE_LEGAL_HOLDS))).andExpect(flash().attributeExists("saved"));
        mockMvc.perform(post("/settings/retention/holds/{id}/folders", hold).param("folderId", "987654").with(csrf())
                .with(as(PermissionEnum.MANAGE_LEGAL_HOLDS))).andExpect(flash().attributeExists("refused"));

        assertThat(page("/files/file-info/" + fileId, PermissionEnum.FILE_INFO_PAGE)).contains("file-retention").doesNotContain("case 7");
        assertThat(page("/settings/retention/holds", PermissionEnum.RETENTION_PAGE)).contains("case 7", "court").doesNotContain("legalHoldForm");
        assertThat(page("/settings/retention/holds/" + hold, PermissionEnum.RETENTION_PAGE, PermissionEnum.MANAGE_LEGAL_HOLDS))
                .contains("holdFolderForm", "holdReleaseForm", "/files/file-info/" + fileId);
        assertThat(page("/settings/retention/holds/" + hold, PermissionEnum.RETENTION_PAGE)).doesNotContain("holdFolderForm", "holdReleaseForm");

        mockMvc.perform(post("/settings/retention/holds/{id}/release", hold).param("note", "over").with(csrf())
                .with(as(PermissionEnum.MANAGE_LEGAL_HOLDS))).andExpect(flash().attributeExists("saved"));
        assertThat(page("/settings/retention/holds/" + hold, PermissionEnum.RETENTION_PAGE, PermissionEnum.MANAGE_LEGAL_HOLDS))
                .contains("hold-release", "over").doesNotContain("holdFolderForm");
    }

    @Test
    @DisplayName("the disposal list: a file due is shown, and goes to the bin only with DISPOSE_FILES and by choice")
    void theDisposalList() throws Exception {
        jdbc.update("UPDATE file_details SET created_at = now() - interval '5 years' WHERE file_info_id = ?", fileId);
        jdbc.update("UPDATE file_info SET created_at = now() - interval '5 years' WHERE id = ?", fileId);
        rules.create(new RetentionRules.Draft("four years", folderId, null, 4, RetentionRules.Unit.YEARS, null), adminId);
        flushAndClear();

        assertThat(page("/settings/retention/disposal", PermissionEnum.RETENTION_PAGE)).contains("four years", "value=\"" + fileId + "\"")
                .doesNotContain("btn-danger");
        mockMvc.perform(post("/settings/retention/disposal").param("fileId", "" + fileId).with(csrf()).with(as(PermissionEnum.RETENTION_PAGE)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/settings/retention/disposal").with(csrf()).with(as(PermissionEnum.DISPOSE_FILES)))
                .andExpect(flash().attributeExists("refused"));
        mockMvc.perform(post("/settings/retention/disposal").param("fileId", "" + fileId, "987654").with(csrf()).with(as(PermissionEnum.DISPOSE_FILES)))
                .andExpect(flash().attributeExists("saved", "refused"));
        assertThat(page("/settings/retention/disposal", PermissionEnum.RETENTION_PAGE)).doesNotContain("four years");
    }

    private String page(String url, PermissionEnum... permissions) throws Exception {
        String page = mockMvc.perform(get(url).with(as(permissions))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain("??");
        return page;
    }

    private RequestPostProcessor as(PermissionEnum... permissions) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(person.getId());
        principal.setUsername(person.getUsername());
        principal.setPassword("irrelevant");
        principal.setEnabled(1);
        principal.setState(0);
        principal.setLoginType(1);
        principal.setPermissions(List.of(permissions));
        return user(principal);
    }

    private int file(int folderId, String name) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription("d");
        request.setFileNameDescription(name);
        request.setFolderId(folderId);
        request.setMultipartFile(new MockMultipartFile("file", name + ".txt", "text/plain", name.getBytes(StandardCharsets.UTF_8)));
        int id = fileService.createNewFile(request, adminId, FileService.PRIVATE).getFileInfoId();
        flushAndClear();
        return id;
    }

    private void flushAndClear() {
        entityManager.flush();
        entityManager.clear();
    }
}

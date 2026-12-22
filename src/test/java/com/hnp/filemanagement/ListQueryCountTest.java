package com.hnp.filemanagement;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.TagGroupService;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.OnlineUserService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import org.springframework.security.core.session.SessionRegistry;
import com.hnp.filemanagement.identity.domain.UserService;
import com.hnp.filemanagement.identity.bootstrap.DataInitializer;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.UserDTO;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.folder.domain.Tag;
import com.hnp.filemanagement.folder.domain.TagGroup;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.folder.persistence.TagRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The list pages cost a fixed number of statements, whatever the number of rows: every association
 * is lazy and {@code open-in-view} is off, so a conversion that follows one per row is a query per
 * row, and nothing else would notice. Each of these used to grow with the list.
 */
@ServiceIntegrationTest
class ListQueryCountTest extends DatabaseSupport {

    private static final int ROWS = 4;

    @Autowired
    private UserService userService;
    @Autowired
    private TagGroupService tagGroupService;
    @Autowired
    private ApiKeyService apiKeyService;
    @Autowired
    private DataInitializer dataInitializer;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private TagRepository tagRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private OnlineUserService onlineUserService;
    @Autowired
    private SessionRegistry sessionRegistry;
    @Autowired
    private FileService fileService;

    private Statistics statistics;

    @BeforeEach
    void setUp() {
        dataInitializer.initialize();
        statistics = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
    }

    @AfterEach
    void tearDown() {
        statistics.setStatisticsEnabled(false);
    }

    @Test
    @DisplayName("the user list is the page and its count - no roles, no permissions per row")
    void theUserList() {
        Role user = roleRepository.findByRoleNameIgnoreCase("USER").orElseThrow();
        Role admin = roleRepository.findByRoleNameIgnoreCase("ADMIN").orElseThrow();
        for (int i = 0; i < ROWS; i++) {
            User account = TestData.user();
            account.getRoles().add(user);
            account.getRoles().add(admin);
            userRepository.save(account);
        }

        // A full page, so that Spring Data runs the count as well: a page it can see is the last
        // one it counts from the rows, and the number would depend on what else is in the table.
        Page<UserDTO> page = statements(2, () -> userService.getUserPage("", ROWS - 1, 0));

        assertThat(page.getContent()).hasSize(ROWS - 1);
    }

    @Test
    @DisplayName("the tag groups list is three queries, and each row counts its own folders and tags")
    void theTagGroupList() {
        User creator = userRepository.save(TestData.user());
        TagGroup counted = null;
        for (int i = 0; i < ROWS; i++) {
            counted = tagGroupRepository.save(TestData.tagGroup(creator, "qc" + TestData.nextSequence()));
        }
        FolderFixture.category(folderRepository, creator, "Qc" + TestData.nextSequence(), counted);
        tagRepository.save(tag(counted, "first"));
        tagRepository.save(tag(counted, "second"));
        int countedId = counted.getId();

        List<TagGroupService.TagGroupRow> rows = statements(3, () -> tagGroupService.rows());

        TagGroupService.TagGroupRow row = rows.stream().filter(r -> r.id() == countedId).findFirst().orElseThrow();
        assertThat(row.folders()).isEqualTo(1);
        assertThat(row.tags()).isEqualTo(2);
        assertThat(row.deletable()).isFalse();
        assertThat(rows).filteredOn(r -> r.id() != countedId && r.name().startsWith("qc"))
                .hasSize(ROWS - 1)
                .allMatch(TagGroupService.TagGroupRow::deletable);
    }

    @Test
    @DisplayName("the API key list is one query, the creators included")
    void theApiKeyList() {
        for (int i = 0; i < ROWS; i++) {
            int creator = userRepository.save(TestData.user()).getId();
            ApiKeyDTO request = new ApiKeyDTO();
            request.setTitle("key " + i);
            apiKeyService.create(request, creator);
        }

        // Two, whatever the number of keys: the keys with their creators, and which of them have an upload
        // policy of their own (2.16.0, roadmap 12.7) - one query for all, never one a key.
        List<ApiKeyDTO> keys = statements(2, () -> apiKeyService.getAll());

        assertThat(keys).hasSizeGreaterThanOrEqualTo(ROWS).allMatch(key -> key.getCreatedBy() != null);
    }

    @Test
    @DisplayName("the online users page is one query for every person signed in, whatever the sessions")
    void theOnlineUsers() {
        List<String> sessions = new java.util.ArrayList<>();
        for (int i = 0; i < ROWS; i++) {
            User account = userRepository.save(TestData.user());
            for (int s = 0; s < 2; s++) {
                String id = "count-" + account.getId() + "-" + s;
                UserDetailsImpl principal = new UserDetailsImpl();
                principal.setId(account.getId());
                principal.setUsername(account.getUsername());
                principal.setPermissions(List.of());
                sessionRegistry.registerNewSession(id, principal);
                sessions.add(id);
            }
        }
        try {
            OnlineUserService.OnlinePage page = statements(1, () -> onlineUserService.page(null));
            assertThat(page.sessions()).isGreaterThanOrEqualTo(ROWS * 2);
            assertThat(page.users()).filteredOn(OnlineUserService.OnlineUser::known).hasSizeGreaterThanOrEqualTo(ROWS);
            // Issue 127: a smaller page fetches only that page's accounts, still in one query.
            OnlineUserService.OnlinePage slice = statements(1, () -> onlineUserService.page(null, "", 0, 2));
            assertThat(slice.users()).hasSize(2);
            assertThat(slice.totalUsers()).isGreaterThanOrEqualTo(ROWS);
        } finally {
            sessions.forEach(sessionRegistry::removeSessionInformation);
        }
    }

    @Test
    @DisplayName("issue 127: the paged file page costs a fixed number of statements regardless of revision count")
    void theFileRevisionsPage() {
        User admin = TestData.user();
        admin.getRoles().add(roleRepository.findByRoleNameIgnoreCase("ADMIN").orElseThrow());
        admin = userRepository.save(admin);
        Folder folder = FolderFixture.chain(folderRepository, tagGroupRepository, admin).tag();

        String baseName = "qc-revs-" + TestData.nextSequence();
        FileInfoDTO first = new FileInfoDTO();
        first.setDescription("qc");
        first.setFileNameDescription(baseName);
        first.setFolderId(folder.getId());
        first.setMultipartFile(new org.springframework.mock.web.MockMultipartFile("file", baseName + ".txt",
                "text/plain", "v1".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        FileDetailsDTO created = fileService.createNewFile(first, admin.getId(), FileService.PRIVATE);
        for (int v = 2; v <= 22; v++) {
            FileUploadDTO next = new FileUploadDTO();
            next.setFileId(created.getFileInfoId());
            next.setFileName(baseName);
            next.setFileNameWithoutExtension(baseName);
            next.setVersion(v);
            next.setType("version");
            next.setFileDetailsDescription("v" + v);
            next.setMultipartFile(new org.springframework.mock.web.MockMultipartFile("file", baseName + ".txt",
                    "text/plain", ("v" + v).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            fileService.createNewFileDetails(next, admin.getId());
        }

        int adminId = admin.getId();
        // Fixed statements: file+folder+creator, role/access check, revisions page, count which are no longer in force (no N+1 per revision).
        FileService.FileRevisionsPage page0 = statements(5, () -> fileService.getFileInfoPage(created.getFileInfoId(), 0, adminId));
        assertThat(page0.revisions().content()).hasSize(20);
        assertThat(page0.revisions().totalElements()).isEqualTo(22);
        assertThat(page0.currentRevision().getVersion()).isEqualTo(22);
    }

    /** Runs {@code call} on an empty persistence context and asserts how many statements it prepared. */
    private <T> T statements(int expected, Supplier<T> call) {
        entityManager.flush();
        entityManager.clear();
        statistics.clear();
        T result = call.get();
        assertThat(statistics.getPrepareStatementCount()).as("statements prepared").isEqualTo(expected);
        return result;
    }

    private static Tag tag(TagGroup group, String name) {
        Tag tag = new Tag();
        tag.setGroup(group);
        tag.setName(name);
        tag.setTitle(name);
        tag.setEnabled(1);
        return tag;
    }
}

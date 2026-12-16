package com.hnp.filemanagement.folder.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.support.FolderFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The tree's "find a file" search — see {@code docs/issues.md}, issue 73: two nodes at different
 * depths of the same category can carry the identical label, so a label alone cannot say where a
 * file lives. A hit has to carry the full chain down to the file, not just its own name.
 *
 * <p>{@code @ServiceIntegrationTest} rather than plain {@code @SpringBootTest} because, unlike its
 * sibling {@link FileTreeTest}, this needs real fixtures to prove the path a hit reports is the
 * file's actual one — the transaction rolls back afterwards so nothing is left for the next class.
 */
@ServiceIntegrationTest
@AutoConfigureMockMvc
class FileTreeSearchTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private FileInfoRepository fileInfoRepository;
    @Autowired
    private FolderRepository folderRepository;

    private FolderFixture.Chain chain;
    private FileInfo fileInfo;

    private static UserDetailsImpl principal(PermissionEnum... permissions) {
        UserDetailsImpl userDetails = new UserDetailsImpl();
        userDetails.setId(1);
        userDetails.setUsername("tester");
        userDetails.setPassword("irrelevant");
        userDetails.setEnabled(1);
        userDetails.setState(0);
        userDetails.setLoginType(0);
        userDetails.setPermissions(List.of(permissions));
        return userDetails;
    }

    @BeforeEach
    void setUp() {
        User creator = userRepository.save(TestData.user());
        // Named like the reported case: a tag folder whose label happens to collide with something
        // else in the tree is exactly what issue 73 is about, but the search has to find it either
        // way - the point of a hit is that it does not depend on the label being unique.
        chain = FolderFixture.chain(folderRepository, tagGroupRepository, creator);
        fileInfo = fileInfoRepository.save(TestData.fileInfo(creator, chain.tag(), "WI-HSE-SA" + TestData.nextSequence()));
    }

    /**
     * The hit is picked out by its id, not taken to be the only one: the id's digits are also a
     * fragment of any name that holds them, and the database is shared by the fork - the
     * {@code scale-0} .. {@code scale-9999} that {@code WebhookScaleTest} leaves behind were a second
     * hit for an id below 10,000, depending on which class ran first.
     */
    @Test
    @DisplayName("a search by exact id finds the file and reports its real path")
    void findsByExactId() throws Exception {
        String hit = "$[?(@.fileId == " + fileInfo.getId() + ")]";
        mockMvc.perform(get("/resource/files/tree/search")
                        .param("query", String.valueOf(fileInfo.getId()))
                        .with(user(principal(PermissionEnum.REST_SEARCH_FILE_TREE)))
                        .header("X-Requested-With", "XMLHttpRequest")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath(hit, org.hamcrest.Matchers.hasSize(1)))
                .andExpect(jsonPath(hit + ".folderIds[0]").value(chain.categoryId()))
                .andExpect(jsonPath(hit + ".folderIds[1]").value(chain.subCategoryId()))
                .andExpect(jsonPath(hit + ".folderIds[2]").value(chain.tagId()))
                .andExpect(jsonPath(hit + ".folderTitles[2]").value(chain.tag().getDisplayName()));
    }

    @Test
    @DisplayName("a search by a fragment of the file name also finds it")
    void findsByNameFragment() throws Exception {
        mockMvc.perform(get("/resource/files/tree/search")
                        .param("query", fileInfo.getFileName().substring(0, 6))
                        .with(user(principal(PermissionEnum.REST_SEARCH_FILE_TREE)))
                        .header("X-Requested-With", "XMLHttpRequest")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.fileId == " + fileInfo.getId() + ")]").exists());
    }

    @Test
    @DisplayName("a query matching nothing is an empty list, not an error")
    void noMatchIsAnEmptyList() throws Exception {
        mockMvc.perform(get("/resource/files/tree/search")
                        .param("query", "no-such-file-anywhere-zzz")
                        .with(user(principal(PermissionEnum.REST_SEARCH_FILE_TREE)))
                        .header("X-Requested-With", "XMLHttpRequest")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    @DisplayName("a Persian-numeral query is treated as text, not as an id that fails to parse")
    void persianDigitsDoNotBlowUpTheSearch() throws Exception {
        mockMvc.perform(get("/resource/files/tree/search")
                        .param("query", "۱۵۷۸")
                        .with(user(principal(PermissionEnum.REST_SEARCH_FILE_TREE)))
                        .header("X-Requested-With", "XMLHttpRequest")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    @DisplayName("issue 129: an exact-id match sorts first even when more than a page of files hold its digits")
    void exactIdSortsFirstAheadOfManyNameMatches() throws Exception {
        User creator = userRepository.save(TestData.user());
        FileInfo target = fileInfoRepository.save(TestData.fileInfo(creator, chain.tag(), "zzz-target-" + TestData.nextSequence()));
        int targetId = target.getId();
        // Create 25 files whose names sort alphabetically before "zzz-target" and all contain targetId's digits.
        for (int i = 0; i < 25; i++) {
            fileInfoRepository.save(TestData.fileInfo(creator, chain.tag(),
                    String.format("aaa-%02d-%d-noise", i, targetId)));
        }

        mockMvc.perform(get("/resource/files/tree/search")
                        .param("query", String.valueOf(targetId))
                        .with(user(principal(PermissionEnum.REST_SEARCH_FILE_TREE)))
                        .header("X-Requested-With", "XMLHttpRequest")
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].fileId").value(targetId));
    }

    @Test
    @DisplayName("the endpoint refuses someone without the permission")
    void refusesSomeoneWithoutThePermission() throws Exception {
        mockMvc.perform(get("/resource/files/tree/search")
                        .param("query", "anything")
                        .with(user(principal()))
                        .accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }
}

package com.hnp.filemanagement.webdav;

import com.hnp.filemanagement.folder.domain.FolderClassAssignment;
import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.form.FormMode;
import com.hnp.filemanagement.form.FormTarget;
import com.hnp.filemanagement.form.MetadataFormSettings;
import com.hnp.filemanagement.support.ClassFixture;
import com.hnp.filemanagement.file.domain.DownloadChannel;
import com.hnp.filemanagement.file.domain.DownloadRecorder;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileLockDTO;
import com.hnp.filemanagement.file.domain.FileLockService;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.UserHomeService;
import com.hnp.filemanagement.folder.domain.FolderContentService;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.identity.signin.SignInRecorder;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end WebDAV (RFC 4918) integration tests covering authentication, folder grants,
 * read/write/versioning, Recycle Bin deletes, Windows Explorer 0-byte staging, and the full
 * Microsoft Office safe-save & LOCK/UNLOCK sequence (roadmap 13.19).
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "filemanagement.folder-access.enabled=true",
        "filemanagement.webdav.enabled=true",
        "filemanagement.webdav.require-https=false"
})
class WebDavEndToEndTest extends DatabaseSupport {

    private static final String RAW_PASS = "StrongPass#2026!";

    @Autowired
    private com.hnp.filemanagement.retention.LegalHolds legalHolds;
    @Autowired private AppSettingService settings;
    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private FolderService folderService;
    @Autowired private UserHomeService homes;
    @Autowired private FolderContentService explorer;
    @Autowired private FolderRepository folderRepository;
    @Autowired private FileInfoRepository fileInfoRepository;
    @Autowired private FileDetailsRepository fileDetailsRepository;
    @Autowired private FileLockService fileLockService;
    @Autowired private DownloadRecorder downloadRecorder;
    @Autowired private SignInRecorder signInRecorder;
    @Autowired private JdbcTemplate jdbc;

    @Autowired
    private FolderClassService folderClassService;
    @Autowired
    private FolderClassAssignment folderClassAssignment;
    @Autowired
    private MetadataFormSettings metadataFormSettings;
    private User admin;
    private User alice;
    private User bob;
    private User noDavUser;
    private String suffix;
    private Folder sharedRoot;
    private Folder writableFolder;
    private Folder readOnlyFolder;
    private Folder secretFolder;

    @BeforeEach
    void setUp() {
        suffix = String.valueOf(TestData.nextSequence());
        Role adminRole = ensureRole("DAV_SUPER_" + suffix, PermissionEnum.ADMIN);
        Role davUserRole = ensureRole("DAV_EDITOR_" + suffix,
                PermissionEnum.WEBDAV_ACCESS,
                PermissionEnum.REST_GET_FOLDER_CONTENT,
                PermissionEnum.DOWNLOAD_FILE,
                PermissionEnum.SAVE_NEW_FILE,
                PermissionEnum.SAVE_NEW_FILE_DETAILS,
                PermissionEnum.REST_CREATE_FOLDER,
                PermissionEnum.REST_RENAME_FOLDER,
                PermissionEnum.REST_MOVE_FOLDER,
                PermissionEnum.REST_MOVE_FILE_INFO,
                PermissionEnum.REST_DELETE_FILE_INFO,
                PermissionEnum.REST_DELETE_FOLDER,
                PermissionEnum.CHECK_OUT_FILE);
        Role basicWebOnlyRole = ensureRole("NO_DAV_" + suffix,
                PermissionEnum.DOWNLOAD_FILE);

        admin = createUser("davadmin_" + suffix, adminRole);
        alice = createUser("davalice_" + suffix, davUserRole);
        bob = createUser("davbob_" + suffix, davUserRole);
        noDavUser = createUser("davnone_" + suffix, basicWebOnlyRole);

        Folder root = folderService.root();
        grant(admin, root, FolderPermission.WRITE);
        sharedRoot = folderRepository.findById(
                folderService.create(root.getId(), "DavWork_" + suffix, "DavWork", null, "DavGroup_" + suffix, admin.getId()).id()
        ).orElseThrow();
        writableFolder = folderRepository.findById(
                folderService.create(sharedRoot.getId(), "Projects", "Projects", null, null, admin.getId()).id()
        ).orElseThrow();
        readOnlyFolder = folderRepository.findById(
                folderService.create(sharedRoot.getId(), "Policies", "Policies", null, null, admin.getId()).id()
        ).orElseThrow();
        secretFolder = folderRepository.findById(
                folderService.create(sharedRoot.getId(), "Executive", "Executive", null, null, admin.getId()).id()
        ).orElseThrow();

        grant(alice, writableFolder, FolderPermission.WRITE);
        grant(alice, readOnlyFolder, FolderPermission.READ);
        grant(bob, writableFolder, FolderPermission.WRITE);
    }

    @Test
    @DisplayName("DELETE respects both delete permissions and folder scope for files, containers and entire subtrees")
    void deleteRequiresBothScopeAndPermission() throws Exception {
        String base = "/dav/" + sharedRoot.getName();
        var owner = httpBasic(admin.getUsername(), RAW_PASS);
        var reader = createUser("reader_" + suffix, ensureRole("DAV_DELETE_" + suffix,
                PermissionEnum.WEBDAV_ACCESS, PermissionEnum.REST_GET_FOLDER_CONTENT, PermissionEnum.DOWNLOAD_FILE,
                PermissionEnum.REST_DELETE_FILE_INFO, PermissionEnum.REST_DELETE_FOLDER, PermissionEnum.REST_DELETE_FOLDER_TREE));
        grant(reader, readOnlyFolder, FolderPermission.READ);
        var auth = httpBasic(reader.getUsername(), RAW_PASS);
        var writer = createUser("writer_" + suffix, ensureRole("DAV_WRITE_" + suffix,
                PermissionEnum.WEBDAV_ACCESS, PermissionEnum.REST_GET_FOLDER_CONTENT, PermissionEnum.DOWNLOAD_FILE,
                PermissionEnum.SAVE_NEW_FILE));
        grant(writer, readOnlyFolder, FolderPermission.WRITE);
        String tree = base + "/Policies/Subtree";
        String file = tree + "/keep.txt";
        mockMvc.perform(dav("MKCOL", tree).with(owner)).andExpect(status().isCreated());
        mockMvc.perform(put(file).content("must remain").with(owner)).andExpect(status().isCreated());
        for (String path : List.of(file, tree, base + "/Policies", "/dav/")) {
            mockMvc.perform(delete(path).with(auth)).andExpect(status().isForbidden());
            mockMvc.perform(delete(path).with(httpBasic(writer.getUsername(), RAW_PASS))).andExpect(status().isForbidden());
        }
        mockMvc.perform(delete(base + "/Executive").with(auth)).andExpect(status().isNotFound());
        mockMvc.perform(get(file).with(auth)).andExpect(status().isOk()).andExpect(content().string("must remain"));
        assertThat(folderRepository.existsById(secretFolder.getId())).isTrue();
    }

    @Test
    @DisplayName("What a legal hold keeps is a 409 to a DELETE and to a MOVE out of its folder, and stays where it is")
    void aHeldFileIsNotDeleted() throws Exception {
        String base = "/dav/" + sharedRoot.getName();
        var owner = httpBasic(admin.getUsername(), RAW_PASS);
        String file = base + "/Policies/held.txt";
        mockMvc.perform(put(file).content("evidence").with(owner)).andExpect(status().isCreated());
        int hold = legalHolds.place("case", "reason", admin.getId());
        legalHolds.holdFolder(hold, readOnlyFolder.getId(), admin.getId());
        mockMvc.perform(delete(file).with(owner)).andExpect(status().isConflict());
        mockMvc.perform(delete(base + "/Policies").with(owner)).andExpect(status().isConflict());
        mockMvc.perform(dav("MOVE", file).header("Destination", "http://localhost" + base + "/Executive/held.txt").with(owner))
                .andExpect(status().isConflict());
        mockMvc.perform(get(file).with(owner)).andExpect(status().isOk()).andExpect(content().string("evidence"));
        legalHolds.release(hold, "over", admin.getId());
        mockMvc.perform(delete(file).with(owner)).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("A dotted username opens its empty home and writes there, without listing or changing other homes")
    void personalHomeMatchesExplorer() throws Exception {
        Role role = ensureRole("DAV_HOME_" + suffix, PermissionEnum.WEBDAV_ACCESS, PermissionEnum.FILE_EXPLORER_PAGE,
                PermissionEnum.SAVE_NEW_FILE, PermissionEnum.DOWNLOAD_FILE, PermissionEnum.REST_DELETE_FOLDER,
                PermissionEnum.REST_CREATE_FOLDER, PermissionEnum.REST_RENAME_FOLDER);
        User member = createUser("m.khabazadeh" + suffix, role);
        Folder home = homes.ensureHome(member.getId(), admin.getId());
        homes.ensureHome(bob.getId(), admin.getId());
        var auth = httpBasic(member.getUsername(), RAW_PASS);
        String parent = "/dav/" + homes.profiles().getName();
        String path = parent + "/" + member.getUsername();
        assertThat(explorer.contentOf(home.getId(), 0, 20, member.getId()).writable()).isTrue();
        String listing = mockMvc.perform(dav("PROPFIND", parent).with(auth))
                .andExpect(status().is(207)).andReturn().getResponse().getContentAsString();
        assertThat(listing).contains(path + "/", "Win32FileAttributes").doesNotContain(bob.getUsername());
        for (String url : List.of(path, path + "/")) {
            mockMvc.perform(dav("PROPFIND", url).with(auth)).andExpect(status().is(207))
                    .andExpect(content().string(containsString("collection")));
        }
        mockMvc.perform(dav("PROPFIND", parent + "/" + bob.getUsername()).with(auth)).andExpect(status().isNotFound());
        mockMvc.perform(dav("MKCOL", parent + "/Other").with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(delete(path).with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(put(path + "/a+b.txt").content("personal text").with(auth)).andExpect(status().isCreated());
        mockMvc.perform(get(path + "/a+b.txt").with(auth)).andExpect(status().isOk())
                .andExpect(content().string("personal text"));
        mockMvc.perform(get(path + "/a+b.txt").with(httpBasic(bob.getUsername(), RAW_PASS)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("A missing parent and a hidden one answer alike, a taken name is no new folder, and a copy to a temporary name stays private")
    void namesAnswerWithoutDisclosing() throws Exception {
        var auth = httpBasic(alice.getUsername(), RAW_PASS);
        String base = "/dav/" + sharedRoot.getName();
        for (String parent : List.of("/Executive", "/NoSuchFolder")) {
            mockMvc.perform(put(base + parent + "/x.txt").content("text").with(auth)).andExpect(status().isConflict());
            mockMvc.perform(dav("MKCOL", base + parent + "/New").with(auth)).andExpect(status().isConflict());
        }
        mockMvc.perform(dav("MKCOL", base + "/Projects/Kept").with(auth)).andExpect(status().isCreated());
        mockMvc.perform(dav("MKCOL", base + "/Projects/Kept").with(auth)).andExpect(status().isMethodNotAllowed());

        mockMvc.perform(put(base + "/Projects/note.txt").content("the note").with(auth)).andExpect(status().isCreated());
        mockMvc.perform(dav("COPY", base + "/Projects/note.txt").with(auth)
                .header("Destination", "http://localhost" + base + "/Projects/~WRL0009.tmp")).andExpect(status().isCreated());
        mockMvc.perform(get(base + "/Projects/~WRL0009.tmp").with(auth)).andExpect(status().isOk())
                .andExpect(content().string("the note"));
        mockMvc.perform(get(base + "/Projects/~WRL0009.tmp").with(httpBasic(bob.getUsername(), RAW_PASS)))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("Explorer's empty upload renamed before its bytes come is still an upload to finish, not an empty file")
    void renamedPlaceholderIsStillAwaited() throws Exception {
        var auth = httpBasic(alice.getUsername(), RAW_PASS);
        String base = "/dav/" + sharedRoot.getName() + "/Projects";
        mockMvc.perform(put(base + "/first.txt").content(new byte[0]).with(auth)).andExpect(status().isCreated());
        mockMvc.perform(dav("MOVE", base + "/first.txt").with(auth)
                .header("Destination", "http://localhost" + base + "/second.txt")).andExpect(status().isCreated());
        assertThat(fileInfoRepository.findByFolderIdAndFileNameWithDetails(writableFolder.getId(), "second")).isEmpty();
        mockMvc.perform(put(base + "/second.txt").content("now with text").with(auth)).andExpect(status().is2xxSuccessful());
        mockMvc.perform(get(base + "/second.txt").with(auth)).andExpect(status().isOk())
                .andExpect(content().string("now with text"));
    }

    @Test
    @DisplayName("The drive does not check an unchanged password again, and refuses a changed or disabled account at once")
    void passwordCheckedOnceButAccountEveryTime() throws Exception {
        String base = "/dav/" + sharedRoot.getName();
        var auth = httpBasic(alice.getUsername(), RAW_PASS);
        mockMvc.perform(dav("PROPFIND", base).with(auth)).andExpect(status().is(207));
        mockMvc.perform(dav("PROPFIND", base).with(httpBasic(alice.getUsername(), "not it")))
                .andExpect(status().isUnauthorized());

        jdbc.update("DELETE FROM user_folder WHERE user_id = ?", alice.getId());
        mockMvc.perform(dav("PROPFIND", base + "/Projects").with(auth)).andExpect(status().isNotFound());

        jdbc.update("UPDATE app_user SET password = ? WHERE id = ?", passwordEncoder.encode("Another#2026!"), alice.getId());
        mockMvc.perform(dav("PROPFIND", "/dav/").with(auth)).andExpect(status().isUnauthorized());
        mockMvc.perform(dav("PROPFIND", "/dav/").with(httpBasic(alice.getUsername(), "Another#2026!")))
                .andExpect(status().is(207));
        jdbc.update("UPDATE app_user SET enabled = 0 WHERE id = ?", alice.getId());
        mockMvc.perform(dav("PROPFIND", "/dav/").with(httpBasic(alice.getUsername(), "Another#2026!")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Drive admission alone grants neither browsing nor upload, scratch or metadata rights")
    void drivePermissionDoesNotReplaceWebPermissions() throws Exception {
        User guest = createUser("davguest_" + suffix, ensureRole("DAV_GUEST_" + suffix, PermissionEnum.WEBDAV_ACCESS));
        grant(guest, writableFolder, FolderPermission.WRITE);
        var auth = httpBasic(guest.getUsername(), RAW_PASS);
        String base = "/dav/" + sharedRoot.getName() + "/Projects";
        mockMvc.perform(dav("PROPFIND", base).with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(dav("PROPPATCH", base).with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(put(base + "/a.txt").content("sample").with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(put(base + "/~WRL001.tmp").content("private").with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(dav("LOCK", base + "/a.txt").with(auth)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("MOVE cannot turn rename into deletion, cross mounts, or move a read-only source")
    void unsafeMovesPreserveOriginal() throws Exception {
        var auth = httpBasic(alice.getUsername(), RAW_PASS);
        String base = "/dav/" + sharedRoot.getName();
        String src = base + "/Projects/file.txt";
        mockMvc.perform(put(src).content("version one").with(auth)).andExpect(status().isCreated());
        mockMvc.perform(dav("MOVE", src).header("Destination", base + "/Projects/renamed.txt").with(auth))
                .andExpect(status().isConflict());
        for (String destination : List.of("/dav-other/example.txt", "https://other.invalid" + src)) {
            mockMvc.perform(dav("COPY", src).header("Destination", destination).with(auth))
                    .andExpect(status().isBadRequest());
        }
        String policy = base + "/Policies/policy.txt";
        mockMvc.perform(put(policy).content("policy").with(httpBasic(admin.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());
        mockMvc.perform(dav("MOVE", policy).header("Destination", base + "/Projects/~WRL01.tmp").with(auth))
                .andExpect(status().isForbidden());
        mockMvc.perform(dav("PROPPATCH", policy).with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(delete(policy).with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(get(src).with(auth)).andExpect(content().string("version one"));
        mockMvc.perform(get(policy).with(auth)).andExpect(content().string("policy"));
    }

    @Test
    @DisplayName("Forced password change also blocks authenticated drive browsing")
    void passwordChangeRequired() throws Exception {
        alice.setMustChangePassword(true);
        userRepository.saveAndFlush(alice);
        mockMvc.perform(dav("PROPFIND", "/dav/").with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("IMS protection covers direct writes, Office staging and deletes even for administrators")
    void managedTreeIsProtected() throws Exception {
        var auth = httpBasic(admin.getUsername(), RAW_PASS);
        String base = "/dav/" + sharedRoot.getName() + "/Projects/";
        mockMvc.perform(put(base + "before.txt").content("original").with(auth)).andExpect(status().isCreated());
        Integer previous = settings.getDocControlRootFolderId().orElse(null);
        try {
            settings.setDocControlRootFolderId(sharedRoot.getId(), admin.getId());
            for (String name : List.of("new.txt", "before.txt", "~WRL22.tmp")) {
                mockMvc.perform(put(base + name).content("changed").with(auth)).andExpect(status().isForbidden());
            }
            mockMvc.perform(delete(base + "before.txt").with(auth)).andExpect(status().isForbidden());
            mockMvc.perform(get(base + "before.txt").with(auth)).andExpect(content().string("original"));
        } finally {
            settings.setDocControlRootFolderId(previous, admin.getId());
        }
    }

    @Test
    @DisplayName("Office staging enforces lock tokens and refuses to overwrite a protected destination")
    void temporaryFilePreconditions() throws Exception {
        var auth = httpBasic(alice.getUsername(), RAW_PASS);
        String path = "/dav/" + sharedRoot.getName() + "/Projects/~WRL" + java.util.UUID.randomUUID() + ".tmp";
        mockMvc.perform(put(path).content("one").with(auth)).andExpect(status().isCreated());
        String token = mockMvc.perform(dav("LOCK", path).with(auth)).andReturn().getResponse().getHeader("Lock-Token");
        mockMvc.perform(dav("UNLOCK", path).with(auth).header("Lock-Token", "invalid"))
                .andExpect(status().isPreconditionFailed());
        mockMvc.perform(dav("UNLOCK", path).with(auth).header("Lock-Token", token)).andExpect(status().isNoContent());
        mockMvc.perform(put(path + ".tmp").content("two").with(auth)).andExpect(status().isCreated());
        mockMvc.perform(dav("MOVE", path).with(auth).header("Destination", path + ".tmp").header("Overwrite", "F"))
                .andExpect(status().isPreconditionFailed());
        mockMvc.perform(get(path).with(auth)).andExpect(content().string("one"));
        mockMvc.perform(get(path + ".tmp").with(auth)).andExpect(content().string("two"));
    }

    @Test
    @DisplayName("Selecting one format cannot remove or relocate the rest of a document")
    void multiFormatOperationsPreserveSiblings() throws Exception {
        var auth = httpBasic(alice.getUsername(), RAW_PASS);
        String base = "/dav/" + sharedRoot.getName() + "/Projects/";
        mockMvc.perform(put(base + "draft.txt").content("text").with(auth)).andExpect(status().isCreated());
        byte[] word = createMinimalDocx("Word");
        mockMvc.perform(put(base + "draft.docx").content(word).with(auth)).andExpect(status().isNoContent());
        mockMvc.perform(dav("MKCOL", base + "Archive").with(auth)).andExpect(status().isCreated());
        mockMvc.perform(delete(base + "draft.txt").with(auth)).andExpect(status().isConflict());
        mockMvc.perform(dav("MOVE", base + "draft.docx").with(auth)
                .header("Destination", base + "Archive/draft.docx")).andExpect(status().isConflict());
        mockMvc.perform(get(base + "draft.txt").with(auth)).andExpect(content().string("text"));
        mockMvc.perform(get(base + "draft.docx").with(auth)).andExpect(content().bytes(word));
    }

    @Test
    @DisplayName("Invalid names, blocked extensions and mismatched bytes never create a DMS file")
    void refusedUploadsLeaveNoFiles() throws Exception {
        var auth = httpBasic(alice.getUsername(), RAW_PASS);
        String base = "/dav/" + sharedRoot.getName() + "/Projects/";
        for (String name : List.of("CON.txt", "bad.html", "bad.docx")) {
            mockMvc.perform(put(base + name).content("not a document").with(auth)).andExpect(status().isBadRequest());
        }
        mockMvc.perform(put(base + "empty.html").content(new byte[0]).with(auth)).andExpect(status().isBadRequest());
        assertThat(fileInfoRepository.findByFolderIdIn(List.of(writableFolder.getId()))).isEmpty();
    }

    @Test
    @DisplayName("OPTIONS advertises RFC 4918 Class 2 and authentication/authorization gates /dav/**")
    void optionsAuthAndSignInAudit() throws Exception {
        // Anonymous -> 401 with Basic challenge
        mockMvc.perform(options("/dav/"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, containsString("Basic")));

        // Wrong password -> 401 and recorded in sign_in_event under channel DAV
        mockMvc.perform(dav("PROPFIND", "/dav/")
                        .header("Depth", "0")
                        .with(httpBasic(alice.getUsername(), "WrongPass!999")))
                .andExpect(status().isUnauthorized());
        signInRecorder.flush();
        List<Map<String, Object>> events = jdbc.queryForList(
                "SELECT channel, event, reason FROM sign_in_event WHERE username = ? ORDER BY id DESC",
                alice.getUsername());
        assertThat(events).isNotEmpty();
        assertThat(events.getFirst())
                .containsEntry("channel", "DAV")
                .containsEntry("event", "SIGN_IN_FAILED");

        // Valid credentials without WEBDAV_ACCESS -> 403
        mockMvc.perform(options("/dav/")
                        .with(httpBasic(noDavUser.getUsername(), RAW_PASS)))
                .andExpect(status().isForbidden());

        // Authorized user gets RFC 4918 Class 2 capabilities
        mockMvc.perform(options("/dav/")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isOk())
                .andExpect(header().string("DAV", "1, 2"))
                .andExpect(header().string("MS-Author-Via", "DAV"))
                .andExpect(header().string(HttpHeaders.ALLOW, containsString("PROPFIND")))
                .andExpect(header().string(HttpHeaders.ALLOW, containsString("LOCK")))
                .andExpect(header().string(HttpHeaders.ALLOW, containsString("UNLOCK")));
    }

    @Test
    @DisplayName("PROPFIND honours folder grants, rejects Depth: infinity, and supports PROPPATCH")
    void propfindVisibilityAndDepthRules() throws Exception {
        // Depth: infinity is rejected with 403 and RFC 4918 propfind-finite-depth error XML
        mockMvc.perform(dav("PROPFIND", "/dav/")
                        .header("Depth", "infinity")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("propfind-finite-depth")));

        // Alice lists DavWork_<suffix>: sees Projects and Policies, NEVER Executive
        String xml = mockMvc.perform(dav("PROPFIND", "/dav/" + sharedRoot.getName() + "/")
                        .header("Depth", "1")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().is(207))
                .andReturn().getResponse().getContentAsString();
        assertThat(xml).contains("Projects", "Policies").doesNotContain("Executive");

        // Direct PROPFIND on ungranted folder returns 404 (not leaked)
        mockMvc.perform(dav("PROPFIND", "/dav/" + sharedRoot.getName() + "/Executive/")
                        .header("Depth", "0")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNotFound());

        // Read-only grant refuses PUT and MKCOL with 403
        mockMvc.perform(put("/dav/" + sharedRoot.getName() + "/Policies/blocked.txt")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("cannot write here".getBytes(StandardCharsets.UTF_8))
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isForbidden());

        mockMvc.perform(dav("MKCOL", "/dav/" + sharedRoot.getName() + "/Policies/SubDir")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isForbidden());

        // PROPPATCH returns 207 Multi-Status so Explorer / Office property writes succeed
        mockMvc.perform(dav("PROPPATCH", "/dav/" + sharedRoot.getName() + "/Projects")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().is(207))
                .andExpect(content().string(containsString("HTTP/1.1 200 OK")));
    }

    @Test
    @DisplayName("PUT stages Windows Explorer 0-byte uploads, versions updates without overwrite, GET records DAV download, COPY/MOVE/DELETE work with Recycle Bin")
    void explorerWriteVersionDownloadCopyMoveAndRecycleBin() throws Exception {
        String basePath = "/dav/" + sharedRoot.getName() + "/Projects";

        // 1. Windows Explorer drag-and-drop: 0-byte PUT followed by real bytes -> single clean v1
        mockMvc.perform(put(basePath + "/notes.txt")
                        .content(new byte[0])
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());
        assertThat(fileInfoRepository.findByFolderIdAndFileName(writableFolder.getId(), "notes")).isEmpty();

        byte[] v1Bytes = "Release plan version 1".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(put(basePath + "/notes.txt")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(v1Bytes)
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());

        FileInfo fi = fileInfoRepository.findByFolderIdAndFileName(writableFolder.getId(), "notes").orElseThrow();
        assertThat(fi.getLastVersion()).isEqualTo(1);

        // 2. Second PUT on same file creates version 2 (never overwrites!)
        byte[] v2Bytes = "Release plan version 2 updated".getBytes(StandardCharsets.UTF_8);
        mockMvc.perform(put(basePath + "/notes.txt")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(v2Bytes)
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        FileInfo refreshed = fileInfoRepository.findById(fi.getId()).orElseThrow();
        assertThat(refreshed.getLastVersion()).isEqualTo(2);
        List<FileDetails> revisions = fileDetailsRepository.findByFileInfoIdIn(List.of(fi.getId()));
        assertThat(revisions).hasSize(2);

        // 3. HEAD and GET return latest bytes + ETag, and GET records download under channel DAV
        mockMvc.perform(head(basePath + "/notes.txt")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, v2Bytes.length));

        MvcResult getRes = mockMvc.perform(get(basePath + "/notes.txt")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(getRes.getResponse().getContentAsByteArray()).isEqualTo(v2Bytes);

        downloadRecorder.flush();
        Integer davDownloads = jdbc.queryForObject(
                "SELECT count(*) FROM file_download WHERE file_info_id = ? AND channel = ?",
                Integer.class, fi.getId(), DownloadChannel.DAV.name());
        assertThat(davDownloads).isEqualTo(1);

        // 4. MKCOL creates a child folder, COPY copies file into it, Overwrite: F returns 412
        mockMvc.perform(dav("MKCOL", basePath + "/Archive")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());

        mockMvc.perform(dav("COPY", basePath + "/notes.txt")
                        .header("Destination", "http://localhost" + basePath + "/Archive/notes.txt")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());

        mockMvc.perform(dav("COPY", basePath + "/notes.txt")
                        .header("Destination", basePath + "/Archive/notes.txt")
                        .header("Overwrite", "F")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isPreconditionFailed());

        // 4b. MOVE renames folder (Archive -> Archive2026) and moves file into another folder
        mockMvc.perform(dav("MOVE", basePath + "/Archive")
                        .header("Destination", basePath + "/Archive2026")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        mockMvc.perform(dav("MKCOL", basePath + "/Inbox")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());

        mockMvc.perform(dav("MOVE", basePath + "/Archive2026/notes.txt")
                        .header("Destination", basePath + "/Inbox/notes.txt")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        // 5. Non-empty folder DELETE without REST_DELETE_FOLDER_TREE -> 403; Admin deletes to Recycle Bin
        mockMvc.perform(delete(basePath + "/Inbox")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isForbidden());

        mockMvc.perform(delete(basePath + "/Inbox")
                        .with(httpBasic(admin.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        // Empty folder DELETE succeeds for user with REST_DELETE_FOLDER
        mockMvc.perform(delete(basePath + "/Archive2026")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        // 6. File DELETE moves the file to Recycle Bin (/0/...) rather than destroying it
        mockMvc.perform(delete(basePath + "/notes.txt")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        FileInfo trashed = fileInfoRepository.findByIdWithFolderAndLock(fi.getId()).orElseThrow();
        assertThat(trashed.getFolder().getPath()).startsWith("/0/");
    }

    @Test
    @DisplayName("Full Microsoft Office safe-save sequence with LOCK/UNLOCK, 423 conflict, and private scratch isolation")
    void officeSafeSaveAndLockingEndToEnd() throws Exception {
        String basePath = "/dav/" + sharedRoot.getName() + "/Projects";
        byte[] docxV1 = createMinimalDocx("Quarterly Report v1");
        byte[] docxV2 = createMinimalDocx("Quarterly Report v2 edited in Word");

        // Initial document uploaded by Alice
        mockMvc.perform(put(basePath + "/report.docx")
                        .contentType("application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                        .content(docxV1)
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());

        FileInfo original = fileInfoRepository.findByFolderIdAndFileName(writableFolder.getId(), "report").orElseThrow();
        String originalExternalId = original.getExternalId();

        // Step 1: Word acquires an exclusive RFC 4918 LOCK -> backed by FileLockService (13.4)
        MvcResult lockRes = mockMvc.perform(dav("LOCK", basePath + "/report.docx")
                        .header("Timeout", "Second-3600")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isOk())
                .andExpect(header().string("Lock-Token", containsString("opaquelocktoken:")))
                .andExpect(content().string(containsString("activelock")))
                .andReturn();
        String lockTokenHeader = lockRes.getResponse().getHeader("Lock-Token");

        FileLockDTO lockStatus = fileLockService.statusOf(original.getId(), alice.getId());
        assertThat(lockStatus.locked()).isTrue();
        assertThat(lockStatus.heldByCurrentUser()).isTrue();

        // Step 2: Bob trying to PUT, DELETE, or LOCK the locked file gets RFC 4918 423 Locked!
        mockMvc.perform(put(basePath + "/report.docx")
                        .content(docxV2)
                        .with(httpBasic(bob.getUsername(), RAW_PASS)))
                .andExpect(status().is(423));

        mockMvc.perform(delete(basePath + "/report.docx")
                        .with(httpBasic(bob.getUsername(), RAW_PASS)))
                .andExpect(status().is(423));

        mockMvc.perform(dav("LOCK", basePath + "/report.docx")
                        .with(httpBasic(bob.getUsername(), RAW_PASS)))
                .andExpect(status().is(423));

        // Step 3: Word writes owner lock file (~$report.docx) & temp file (~WRL0001.tmp) into Alice's private scratch
        mockMvc.perform(put(basePath + "/~$report.docx")
                        .content("Alice".getBytes(StandardCharsets.UTF_8))
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());

        mockMvc.perform(put(basePath + "/~WRL0001.tmp")
                        .content(docxV2)
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());

        // Scratch files are visible in Alice's PROPFIND, NEVER in Bob's PROPFIND, and NOT in DMS file_info!
        String aliceListing = mockMvc.perform(dav("PROPFIND", basePath + "/")
                        .header("Depth", "1")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().is(207))
                .andReturn().getResponse().getContentAsString();
        assertThat(aliceListing).contains("~$report.docx", "~WRL0001.tmp", "report.docx");

        String bobListing = mockMvc.perform(dav("PROPFIND", basePath + "/")
                        .header("Depth", "1")
                        .with(httpBasic(bob.getUsername(), RAW_PASS)))
                .andExpect(status().is(207))
                .andReturn().getResponse().getContentAsString();
        assertThat(bobListing).contains("report.docx").doesNotContain("~$report.docx", "~WRL0001.tmp");

        // Step 4: Word renames report.docx -> ~WRL0002.tmp (backup to scratch, real DMS file stays intact)
        mockMvc.perform(dav("MOVE", basePath + "/report.docx")
                        .header("Destination", basePath + "/~WRL0002.tmp")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isCreated());

        // Step 5: Word renames ~WRL0001.tmp -> report.docx (commits ONE new DMS version, keeps lock + id + external_id!)
        mockMvc.perform(dav("MOVE", basePath + "/~WRL0001.tmp")
                        .header("Destination", basePath + "/report.docx")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        FileInfo afterSave = fileInfoRepository.findById(original.getId()).orElseThrow();
        assertThat(afterSave.getExternalId()).isEqualTo(originalExternalId);
        assertThat(afterSave.getLastVersion()).isEqualTo(2);
        assertThat(fileDetailsRepository.findByFileInfoIdIn(List.of(original.getId()))).hasSize(2);
        assertThat(fileLockService.statusOf(original.getId(), alice.getId()).locked()).isTrue();

        // Step 6: Word cleans up temp files and sends UNLOCK with Lock-Token
        mockMvc.perform(delete(basePath + "/~WRL0002.tmp")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete(basePath + "/~$report.docx")
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        mockMvc.perform(dav("UNLOCK", basePath + "/report.docx")
                        .header("Lock-Token", lockTokenHeader)
                        .with(httpBasic(alice.getUsername(), RAW_PASS)))
                .andExpect(status().isNoContent());

        assertThat(fileLockService.statusOf(original.getId(), alice.getId()).locked()).isFalse();

        // Downloaded bytes match v2
        byte[] downloaded = mockMvc.perform(get(basePath + "/report.docx")
                        .with(httpBasic(bob.getUsername(), RAW_PASS)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(downloaded).isEqualTo(docxV2);
    }

    @Test
    @DisplayName("Profile page shows WebDAV network-drive card only to users with WEBDAV_ACCESS or ADMIN")
    void profilePageShowsDriveGuideOnlyWhenAuthorized() throws Exception {
        mockMvc.perform(get("/users/{id}", alice.getId())
                        .with(user(principalOf(alice, PermissionEnum.WEBDAV_ACCESS)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"webdav-drive-card\"")))
                .andExpect(content().string(containsString("/dav/")));

        mockMvc.perform(get("/users/{id}", noDavUser.getId())
                        .with(user(principalOf(noDavUser, PermissionEnum.DOWNLOAD_FILE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("id=\"webdav-drive-card\""))));
    }

    private static UserDetailsImpl principalOf(User u, PermissionEnum... permissions) {
        UserDetailsImpl details = new UserDetailsImpl();
        details.setId(u.getId());
        details.setUsername(u.getUsername());
        details.setPassword("irrelevant");
        details.setEnabled(1);
        details.setState(0);
        details.setLoginType(0);
        details.setPermissions(List.of(permissions));
        return details;
    }

    private static MockHttpServletRequestBuilder dav(String method, String uri) {
        return request(HttpMethod.valueOf(method), uri);
    }

    private Role ensureRole(String roleName, PermissionEnum... permissions) {
        Role role = roleRepository.findByRoleNameIgnoreCase(roleName).orElseGet(() -> {
            Role r = TestData.role(roleName);
            return roleRepository.saveAndFlush(r);
        });
        for (PermissionEnum pe : permissions) {
            Permission p = permissionRepository.findByPermissionName(pe).orElseGet(() -> {
                Permission created = new Permission();
                created.setPermissionName(pe);
                created.setDescription(pe.name());
                return permissionRepository.saveAndFlush(created);
            });
            jdbc.update("INSERT INTO permission_role (role_id, permission_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    role.getId(), p.getId());
        }
        return role;
    }

    private User createUser(String username, Role role) {
        User u = TestData.user();
        u.setUsername(username);
        u.setPassword(passwordEncoder.encode(RAW_PASS));
        u.setEnabled(1);
        u.setState(0);
        u.getRoles().add(role);
        return userRepository.saveAndFlush(u);
    }

    private void grant(User user, Folder folder, FolderPermission perm) {
        jdbc.update("INSERT INTO user_folder (user_id, folder_id, permission) VALUES (?, ?, ?)",
                user.getId(), folder.getId(), perm.name());
    }

    private static byte[] createMinimalDocx(String text) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText(text);
            doc.write(baos);
            return baos.toByteArray();
        }
    }

    @Test
    @DisplayName("a compulsory metadata form refuses no save on the drive, the first or the next: Windows could not say why")
    void aFormRefusesNothing() throws Exception {
        classWithForm(writableFolder.getId(), admin.getId());
        String file = "/dav/" + sharedRoot.getName() + "/Projects/formed.txt";
        var auth = httpBasic(alice.getUsername(), RAW_PASS);
        mockMvc.perform(put(file).content("one").with(auth)).andExpect(status().isCreated());
        mockMvc.perform(put(file).content("two").with(auth)).andExpect(status().is2xxSuccessful());
        mockMvc.perform(get(file).with(auth)).andExpect(content().string("two"));
    }

    private int classWithForm(int folderId, int adminId) {
        int id = folderClassService.create(ClassFixture.definition("formed" + TestData.nextSequence(), "با فرم", false, "NONE", null, List.of()), adminId);
        folderClassAssignment.set(folderId, id, adminId);
        metadataFormSettings.save(id, FormTarget.FILE, FormMode.REQUIRE, List.of(
                new MetadataFormSettings.Row("contract-no", "شماره", "TEXT", true, "", "", "", ""),
                new MetadataFormSettings.Row("amount", "مبلغ", "NUMBER", false, "", "", "", "")), adminId);
        return id;
    }
}

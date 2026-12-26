package com.hnp.filemanagement.access;

import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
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
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Access given to one file or folder as a browser, an integration and a network drive meet it (roadmap 13.25): the panel's
 * JSON, the pages, API v1 with a real key, and WebDAV with a real password - each with its own refusals.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true", "filemanagement.webdav.enabled=true",
        "filemanagement.webdav.require-https=false"})
class AccessShareWebTest extends DatabaseSupport {

    private static final String PASSWORD = "StrongPass#2026!";

    @Autowired private MockMvc mockMvc;
    @Autowired private FolderService folderService;
    @Autowired private FolderRepository folders;
    @Autowired private FileService fileService;
    @Autowired private ApiKeyService apiKeys;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entityManager;

    private int adminId;
    private String bucketName;
    private int inbox;
    private int secret;
    private int letter;
    private int other;
    private String letterExternalId;
    private User writer;
    private User person;

    @BeforeEach
    void setUp() {
        User admin = TestData.user();
        admin.getRoles().add(roles.save(TestData.role("ADMIN")));
        adminId = users.save(admin).getId();
        int n = TestData.nextSequence();
        bucketName = "Share" + n;
        int bucket = folder(folders.findFirstByKind(FolderKind.ROOT).orElseThrow().getId(), bucketName, "s" + n);
        inbox = folder(bucket, "Inbox", null);
        secret = folder(bucket, "Secret", null);
        letter = file(inbox, "letter.txt");
        other = file(inbox, "other.txt");
        writer = users.save(TestData.user());
        person = TestData.user();
        person.setPassword(passwordEncoder.encode(PASSWORD));
        person.getRoles().add(driveRole());
        person = users.save(person);
        flush();
        jdbc.update("INSERT INTO user_folder (user_id, folder_id, permission) VALUES (?, ?, 'WRITE')", writer.getId(), inbox);
        letterExternalId = jdbc.queryForObject("SELECT external_id FROM file_info WHERE id = ?", String.class, letter);
    }

    // ------------------------------------------------------------------ the panel

    @Test
    @DisplayName("the panel: who has access, a search for whom, giving for some days, and taking it back")
    void thePanel() throws Exception {
        mockMvc.perform(get("/resource/access/files/{id}", letter).with(user(giver()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("letter")).andExpect(jsonPath("$.file").value(true))
                .andExpect(jsonPath("$.enforced").value(true)).andExpect(jsonPath("$.mayGive").value(true))
                .andExpect(jsonPath("$.shares", hasSize(0)))
                .andExpect(jsonPath("$.grants[?(@.source=='FOLDER_GRANT')].holder").value(writer.getUsername()));
        mockMvc.perform(get("/resource/access/recipients").param("q", person.getLastName()).with(user(giver())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].kind").value("PERSON")).andExpect(jsonPath("$[0].key").value(person.getUsername()));
        mockMvc.perform(get("/resource/access/recipients").param("q", "%").with(user(giver()))).andExpect(jsonPath("$", hasSize(0)));

        String body = "{\"recipientType\":\"PERSON\",\"recipient\":\"" + person.getUsername() + "\",\"days\":7,\"note\":\"سلام\"}";
        String share = JsonPath.read(mockMvc.perform(json(post("/resource/access/files/{id}", letter), body).with(user(giver())))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mockMvc.perform(json(post("/resource/access/files/{id}", letter), body).with(user(giver()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(share));
        flush();
        mockMvc.perform(get("/resource/access/files/{id}", letter).with(user(giver())))
                .andExpect(jsonPath("$.shares", hasSize(1))).andExpect(jsonPath("$.shares[0].people").value(1))
                .andExpect(jsonPath("$.shares[0].share.expiresAt").isNotEmpty());

        mockMvc.perform(delete("/resource/access/files/{id}/{share}", other, share).with(csrf()).with(user(giver()))).andExpect(status().isNotFound());
        mockMvc.perform(delete("/resource/access/files/{id}/{share}", letter, share).with(csrf()).with(user(giver()))).andExpect(status().isNoContent());
        mockMvc.perform(delete("/resource/access/files/{id}/{share}", letter, share).with(csrf()).with(user(giver()))).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("the panel refuses: a missing permission, a folder one may not write to, a request without its token, nonsense")
    void whatThePanelRefuses() throws Exception {
        String body = "{\"recipientType\":\"PERSON\",\"recipient\":\"" + person.getUsername() + "\"}";
        UserDetailsImpl looksOnly = principal(writer.getId(), PermissionEnum.WHO_HAS_ACCESS);
        mockMvc.perform(get("/resource/access/folders/{id}", inbox).with(user(looksOnly))).andExpect(status().isOk());
        mockMvc.perform(json(post("/resource/access/folders/{id}", inbox), body).with(user(looksOnly))).andExpect(status().isForbidden());
        mockMvc.perform(get("/resource/access/recipients").param("q", "a").with(user(looksOnly))).andExpect(status().isForbidden());
        mockMvc.perform(json(post("/resource/access/folders/{id}", secret), body).with(user(giver()))).andExpect(status().isForbidden());
        mockMvc.perform(get("/resource/access/folders/{id}", secret).with(user(giver()))).andExpect(status().isForbidden());
        // the access report's reader looks anywhere, and still gives nowhere
        UserDetailsImpl auditor = principal(person.getId(), PermissionEnum.ACCESS_REPORT_PAGE);
        mockMvc.perform(get("/resource/access/folders/{id}", secret).with(user(auditor))).andExpect(status().isOk())
                .andExpect(jsonPath("$.mayGive").value(false));
        mockMvc.perform(post("/resource/access/folders/{id}", inbox).contentType(MediaType.APPLICATION_JSON).content(body).with(user(giver())))
                .andExpect(status().isForbidden());
        for (String wrong : List.of("{}", "{\"recipientType\":\"PERSON\",\"recipient\":\"no-such\"}",
                "{\"recipientType\":\"PERSON\",\"recipient\":\"" + person.getUsername() + "\",\"days\":0}", "{\"recipientType\":\"KEY\"}", "x")) {
            mockMvc.perform(json(post("/resource/access/files/{id}", letter), wrong).with(user(giver()))).andExpect(status().isBadRequest());
        }
        mockMvc.perform(get("/resource/access/files/{id}", 99_999_999).with(user(giver()))).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ the pages

    @Test
    @DisplayName("the recipient's pages: the file to read with nothing to do on it, and the list of what was shared with them")
    void theRecipientsPages() throws Exception {
        UserDetailsImpl me = principal(person.getId(), PermissionEnum.FILE_INFO_PAGE, PermissionEnum.DOWNLOAD_FILE, PermissionEnum.SHARED_WITH_ME_PAGE,
                PermissionEnum.WHO_HAS_ACCESS, PermissionEnum.REST_DELETE_FILE_INFO, PermissionEnum.CREATE_SHARE_LINK, PermissionEnum.CHECK_OUT_FILE,
                PermissionEnum.FILE_HISTORY_PAGE, PermissionEnum.FILE_DOWNLOADS_PAGE, PermissionEnum.REST_DELETE_FILE_DETAILS,
                PermissionEnum.SAVE_NEW_FILE_DETAILS_PAGE, PermissionEnum.EDIT_FILE_METADATA, PermissionEnum.CONTENT_EXTRACTION_PAGE);
        mockMvc.perform(get("/files/file-info/{id}", letter).with(user(me))).andExpect(status().isForbidden());
        mockMvc.perform(get("/files/shared-with-me").with(user(me))).andExpect(status().isOk()).andExpect(content().string(containsString("هنوز چیزی به شما داده نشده است")));
        give(letter, person);

        String page = mockMvc.perform(get("/files/file-info/{id}", letter).with(user(me))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(page).contains("file-opened-only", "/download").doesNotContain("data-file-action=\"delete\"", "id=\"file-lock-card\"",
                "file-history-title", "file-downloads-title", "id=\"file-access\"", "data-file-action=\"delete-revision\"",
                "data-file-action=\"share\"", "file-details/create", "id=\"edit-file-metadata\"", "/metadata\"");
        mockMvc.perform(get("/files/shared-with-me").with(user(me))).andExpect(status().isOk()).andExpect(content().string(containsString(">letter</bdi>")))
                .andExpect(content().string(containsString("Inbox"))).andExpect(content().string(not(containsString("??"))));

        // and whoever may write sees the button and the whole page
        mockMvc.perform(get("/files/file-info/{id}", letter).with(user(principal(writer.getId(), PermissionEnum.FILE_INFO_PAGE, PermissionEnum.WHO_HAS_ACCESS))))
                .andExpect(status().isOk()).andExpect(content().string(containsString("id=\"file-access\""))).andExpect(content().string(containsString("access-dialog")))
                .andExpect(content().string(not(containsString("file-opened-only"))));
        mockMvc.perform(get("/files/shared-with-me").with(user(principal(person.getId(), PermissionEnum.FILE_INFO_PAGE)))).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ API v1

    @Test
    @DisplayName("API v1 with a key switched on for it: 201, 200 again, listed, 204, then 404 - and recorded as the key's")
    void overTheApi() throws Exception {
        ApiKeyCreatedDTO key = key(true, inbox + ":WRITE");
        String until = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS).toString();
        for (String target : List.of("/api/v1/files/file-info/" + letterExternalId + "/access", "/api/v1/folders/" + inbox + "/access")) {
            String body = "{\"recipientType\":\"PERSON\",\"recipient\":\"" + person.getUsername() + "\",\"expiresAt\":\"" + until + "\",\"note\":\"from the ERP\"}";
            String share = JsonPath.read(mockMvc.perform(withKey(json(post(target), body), key)).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.recipientType").value("PERSON")).andExpect(jsonPath("$.expiresAt").value(until))
                    .andExpect(jsonPath("$.givenByKey").isNotEmpty()).andExpect(jsonPath("$.givenAt").value(org.hamcrest.Matchers.matchesPattern("[-0-9]+T[:0-9]+Z"))).andExpect(jsonPath("$.ended").value(false))
                    .andReturn().getResponse().getContentAsString(), "$.id");
            mockMvc.perform(withKey(json(post(target), body.replace("\"expiresAt\":\"" + until + "\",", "")), key)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(share)).andExpect(jsonPath("$.expiresAt").isEmpty());
            mockMvc.perform(withKey(get(target), key)).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)))
                    .andExpect(jsonPath("$[0].recipient").value(person.getUsername()));
            mockMvc.perform(withKey(delete(target + "/" + share), key)).andExpect(status().isNoContent());
            mockMvc.perform(withKey(delete(target + "/" + share), key)).andExpect(status().isNotFound());
            mockMvc.perform(withKey(delete(target + "/7"), key)).andExpect(status().isBadRequest());
        }
        flush();
        assertThat(jdbc.queryForList("SELECT api_key_id FROM action_history WHERE entity_name = 'AccessShare'", Integer.class)).hasSize(6).containsOnly(key.id());
    }

    @Test
    @DisplayName("API v1 to a group and to a unit, as the guide says it: a role's holders, a unit's people, and those below it only when asked")
    void toARoleAndAUnitOverTheApi() throws Exception {
        ApiKeyCreatedDTO key = key(true, inbox + ":WRITE");
        Role group = roles.save(TestData.role("ACCOUNTANTS" + TestData.nextSequence()));
        User accountant = TestData.user();
        accountant.getRoles().add(group);
        accountant = users.save(accountant);
        User below = users.save(TestData.user());
        flush();
        String code = "FIN" + TestData.nextSequence();
        int finance = unit(code, null);
        int treasury = unit(code + "-T", finance);
        jdbc.update("UPDATE app_user SET org_unit_id = ? WHERE id = ?", finance, person.getId());
        jdbc.update("UPDATE app_user SET org_unit_id = ? WHERE id = ?", treasury, below.getId());

        // a file, to everybody who holds the role
        String file = "/api/v1/files/file-info/" + letterExternalId + "/access";
        opens(accountant, letter, false);
        String share = JsonPath.read(mockMvc.perform(withKey(json(post(file), "{\"recipientType\":\"ROLE\",\"recipient\":\"" + group.getRoleName().toLowerCase() + "\"}"), key))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.recipientType").value("ROLE"))
                .andExpect(jsonPath("$.recipient").value(group.getRoleName())).andReturn().getResponse().getContentAsString(), "$.id");
        opens(accountant, letter, true);
        opens(accountant, other, false);
        opens(person, letter, false);
        mockMvc.perform(withKey(delete(file + "/" + share), key)).andExpect(status().isNoContent());
        opens(accountant, letter, false);

        // a folder, to a unit: its own people, then with those of the units below - a field left out is cleared, not kept
        String folder = "/api/v1/folders/" + inbox + "/access";
        String unit = "{\"recipientType\":\"UNIT\",\"recipient\":\"" + code + "\"%s}";
        mockMvc.perform(withKey(json(post(folder), unit.formatted(",\"note\":\"why\"")), key)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.includeSubUnits").value(false)).andExpect(jsonPath("$.recipientTitle").value("Unit " + code));
        opens(person, other, true);
        opens(below, other, false);
        mockMvc.perform(withKey(json(post(folder), unit.formatted(",\"includeSubUnits\":true")), key)).andExpect(status().isOk())
                .andExpect(jsonPath("$.includeSubUnits").value(true)).andExpect(jsonPath("$.note").isEmpty());
        opens(below, other, true);
        opens(accountant, other, false);

        // a type there is not, a role and a unit there are not
        for (String wrong : List.of("{\"recipientType\":\"GROUP\",\"recipient\":\"x\"}", "{\"recipientType\":\"ROLE\",\"recipient\":\"no-such\"}",
                "{\"recipientType\":\"UNIT\",\"recipient\":\"no-such\"}")) {
            mockMvc.perform(withKey(json(post(folder), wrong), key)).andExpect(status().isBadRequest());
        }
    }

    private void opens(User reader, int file, boolean yes) throws Exception {
        flush();
        mockMvc.perform(get("/files/file-info/{id}", file).with(user(principal(reader.getId(), PermissionEnum.FILE_INFO_PAGE))))
                .andExpect(yes ? status().isOk() : status().isForbidden());
    }

    private int unit(String code, Integer parent) {
        int id = jdbc.queryForObject("""
                INSERT INTO org_unit (external_id, code, name, parent_id, path, depth, active, created_by_user_id, created_at)
                VALUES (gen_random_uuid()::text, ?, ?, ?, '/', ?, TRUE, ?, now()) RETURNING id""", Integer.class, code, "Unit " + code, parent, parent == null ? 0 : 1, adminId);
        jdbc.update("UPDATE org_unit SET path = coalesce((SELECT p.path FROM org_unit p WHERE p.id = ?), '/') || id || '/' WHERE id = ?", parent, id);
        return id;
    }

    @Test
    @DisplayName("API v1 refuses: a key not switched on for it, a folder the key does not write to, a recipient there is not")
    void whatTheApiRefuses() throws Exception {
        String target = "/api/v1/files/file-info/" + letterExternalId + "/access";
        String body = "{\"recipientType\":\"PERSON\",\"recipient\":\"" + person.getUsername() + "\"}";
        ApiKeyCreatedDTO off = key(false, inbox + ":WRITE");
        mockMvc.perform(withKey(get(target), off)).andExpect(status().isForbidden());
        mockMvc.perform(withKey(json(post(target), body), off)).andExpect(status().isForbidden());
        ApiKeyCreatedDTO reads = key(true, inbox + ":READ");
        mockMvc.perform(withKey(json(post(target), body), reads)).andExpect(status().isForbidden());
        ApiKeyCreatedDTO elsewhere = key(true, secret + ":WRITE");
        mockMvc.perform(withKey(get(target), elsewhere)).andExpect(status().isForbidden());
        ApiKeyCreatedDTO on = key(true, inbox + ":WRITE");
        mockMvc.perform(withKey(json(post(target), body.replace(person.getUsername(), "no-such-person")), on)).andExpect(status().isBadRequest());
        mockMvc.perform(withKey(json(post(target), body.replace("}", ",\"expiresAt\":\"2020-01-01T00:00:00Z\"}")), on)).andExpect(status().isBadRequest());
        mockMvc.perform(withKey(json(post("/api/v1/files/file-info/" + letter + "/access"), body), on)).andExpect(status().isBadRequest());
        mockMvc.perform(withKey(json(post("/api/v1/folders/99999999/access"), body), on)).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM access_share", Integer.class)).isZero();
    }

    @Test
    @DisplayName("a share made to the person a key acts for never opens anything to the key")
    void aShareIsNotAKeys() throws Exception {
        jdbc.update("DELETE FROM user_role WHERE user_id = ?", adminId);
        ApiKeyCreatedDTO key = key(false, secret + ":READ");
        jdbc.update("INSERT INTO access_share (external_id, file_info_id, user_id, include_sub_units, created_by, created_at) VALUES (gen_random_uuid()::text, ?, ?, FALSE, ?, now())",
                letter, adminId, writer.getId());
        flush();
        mockMvc.perform(withKey(get("/api/v1/files/file-info/{id}/download", letterExternalId), key)).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ the network drive

    @Test
    @DisplayName("the drive: the file at its own path, alone there, to read - and nothing written, locked, moved or deleted")
    void onTheDrive() throws Exception {
        var auth = httpBasic(person.getUsername(), PASSWORD);
        String folder = "/dav/" + bucketName + "/Inbox";
        mockMvc.perform(dav("PROPFIND", "/dav/").header("Depth", "1").with(auth)).andExpect(status().is(207)).andExpect(content().string(not(containsString(bucketName))));
        mockMvc.perform(get(folder + "/letter.txt").with(auth)).andExpect(status().isNotFound());
        give(letter, person);

        mockMvc.perform(dav("PROPFIND", "/dav/").header("Depth", "1").with(auth)).andExpect(status().is(207)).andExpect(content().string(containsString(bucketName)));
        mockMvc.perform(dav("PROPFIND", "/dav/" + bucketName).header("Depth", "1").with(auth)).andExpect(status().is(207))
                .andExpect(content().string(containsString("Inbox"))).andExpect(content().string(not(containsString("Secret"))));
        mockMvc.perform(dav("PROPFIND", folder).header("Depth", "1").with(auth)).andExpect(status().is(207))
                .andExpect(content().string(containsString("letter.txt"))).andExpect(content().string(not(containsString("other.txt"))));
        mockMvc.perform(get(folder + "/letter.txt").with(auth)).andExpect(status().isOk()).andExpect(content().bytes(TestData.bytesFor("letter.txt")));
        mockMvc.perform(get(folder + "/other.txt").with(auth)).andExpect(status().isNotFound());
        mockMvc.perform(dav("PROPFIND", folder + "/other.txt").with(auth)).andExpect(status().isNotFound());

        mockMvc.perform(put(folder + "/letter.txt").content("changed").with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(put(folder + "/new.txt").content("new").with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(dav("LOCK", folder + "/letter.txt").contentType(MediaType.APPLICATION_XML)
                .content("<?xml version=\"1.0\"?><D:lockinfo xmlns:D=\"DAV:\"><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype></D:lockinfo>")
                .with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(dav("MOVE", folder + "/letter.txt").header("Destination", "http://localhost" + folder + "/mine.txt").with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(delete(folder + "/letter.txt").with(auth)).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_details WHERE file_info_id = ?", Integer.class, letter)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ fixtures

    private UserDetailsImpl giver() {
        return principal(writer.getId(), PermissionEnum.WHO_HAS_ACCESS, PermissionEnum.GIVE_ACCESS);
    }

    private void give(int file, User to) throws Exception {
        mockMvc.perform(json(post("/resource/access/files/{id}", file), "{\"recipientType\":\"PERSON\",\"recipient\":\"" + to.getUsername() + "\"}")
                .with(user(giver()))).andExpect(status().isCreated());
        flush();
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body).with(csrf());
    }

    private static MockHttpServletRequestBuilder dav(String method, String path) {
        return request(HttpMethod.valueOf(method), path);
    }

    private static MockHttpServletRequestBuilder withKey(MockHttpServletRequestBuilder request, ApiKeyCreatedDTO key) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + key.credential());
    }

    private ApiKeyCreatedDTO key(boolean mayGive, String... grants) {
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("ERP " + TestData.nextSequence());
        request.setFolderGrants(List.of(grants));
        request.setMayGiveAccess(mayGive);
        ApiKeyCreatedDTO key = apiKeys.create(request, adminId);
        flush();
        return key;
    }

    /** Everything a drive can ask for, so that what is refused is refused by the folder and not for want of a permission. */
    private Role driveRole() {
        Role role = TestData.role("Drive" + TestData.nextSequence());
        for (PermissionEnum name : List.of(PermissionEnum.WEBDAV_ACCESS, PermissionEnum.REST_GET_FOLDER_CONTENT, PermissionEnum.DOWNLOAD_FILE,
                PermissionEnum.SAVE_NEW_FILE, PermissionEnum.SAVE_NEW_FILE_DETAILS, PermissionEnum.REST_MOVE_FILE_INFO,
                PermissionEnum.REST_DELETE_FILE_INFO, PermissionEnum.CHECK_OUT_FILE)) {
            Permission permission = permissions.findByPermissionName(name).orElseGet(() -> permissions.save(TestData.permission(name)));
            role.getPermissions().add(permission);
        }
        return roles.save(role);
    }

    private int folder(int parent, String name, String tagGroup) {
        return folderService.create(parent, name, name, null, tagGroup, adminId).id();
    }

    private int file(int folder, String name) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription(name);
        request.setFileNameDescription(name);
        request.setFolderId(folder);
        request.setMultipartFile(new MockMultipartFile("file", name, "text/plain", TestData.bytesFor(name)));
        return fileService.createNewFile(request, adminId, FileService.PRIVATE).getFileInfoId();
    }

    private void flush() {
        entityManager.flush();
        entityManager.clear();
    }

    private static UserDetailsImpl principal(int userId, PermissionEnum... held) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(userId);
        principal.setUsername("user" + userId);
        principal.setPassword("irrelevant");
        principal.setEnabled(1);
        principal.setState(0);
        principal.setLoginType(0);
        principal.setPermissions(List.of(held));
        return principal;
    }
}

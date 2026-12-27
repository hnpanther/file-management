package com.hnp.filemanagement.archive;

import com.hnp.filemanagement.file.domain.DownloadRecorder;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A folder as one ZIP: what is in it, for whom, what is refused before it starts, and what is recorded of it. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true",
        "filemanagement.folder-archive.max-files=6", "filemanagement.folder-archive.max-size=1MB"})
class FolderArchiveTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private FolderService folderService;
    @Autowired private FolderRepository folders;
    @Autowired private FileService fileService;
    @Autowired private ApiKeyService apiKeys;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private DownloadRecorder downloadRecorder;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entityManager;

    private int adminId;
    private User reader;
    private String bucketName;
    private int bucket;
    private int company;
    private int statements;
    private int year;
    private int contracts;

    /** The user's own case: a folder a company, its contracts in one below it and its statements in another. */
    @BeforeEach
    void setUp() {
        User admin = TestData.user();
        admin.getRoles().add(roles.save(TestData.role("ADMIN")));
        adminId = users.save(admin).getId();
        reader = users.save(TestData.user());
        int n = TestData.nextSequence();
        bucketName = "Projects" + n;
        bucket = folder(folders.findFirstByKind(FolderKind.ROOT).orElseThrow().getId(), bucketName, "p" + n);
        company = folder(bucket, "شرکت نمونه", null);
        contracts = folder(company, "قراردادها", null);
        statements = folder(company, "صورت وضعیت", null);
        year = folder(statements, "1404", null);
        file(contracts, "قرارداد اصلی.txt", "contract");
        int first = file(statements, "صورت وضعیت 1.txt", "first draft");
        version(first, "صورت وضعیت 1", 2, "first final");
        file(year, "صورت وضعیت 2.txt", "second");
        flush();
    }

    // ------------------------------------------------------------------ what is in it

    @Test
    @DisplayName("by its id on API v1: the folder's files and those below it, the newest revision of each, under the folder's own name")
    void byItsId() throws Exception {
        ApiKeyCreatedDTO key = key(company + ":READ");
        MockHttpServletResponse answer = mockMvc.perform(with(get("/api/v1/folders/{id}/archive", statements), key))
                .andExpect(status().isOk()).andExpect(content().contentType("application/zip"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Archive-Complete", "true")).andExpect(header().string("X-Archive-Files", "2"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, containsString("attachment")))
                .andReturn().getResponse();
        assertThat(answer.getHeader(HttpHeaders.CONTENT_DISPOSITION)).contains("filename*=UTF-8''%D8%B5").contains(".zip");
        assertThat(unzip(answer)).containsExactly(
                Map.entry("صورت وضعیت/صورت وضعیت 1.txt", "first final"),
                Map.entry("صورت وضعیت/1404/صورت وضعیت 2.txt", "second"));
    }

    @Test
    @DisplayName("by its path as S3 names it - with s3:// or not, with the last / or not; one that is not there and one not seen are the same 404")
    void byItsPath() throws Exception {
        ApiKeyCreatedDTO key = key(statements + ":READ");
        String s3Bucket = bucketName.toLowerCase();
        for (String path : List.of(s3Bucket + "/شرکت نمونه/صورت وضعیت/", "s3://" + s3Bucket + "/شرکت نمونه/صورت وضعیت",
                bucketName + "/شرکت نمونه/صورت وضعیت")) {
            assertThat(unzip(mockMvc.perform(with(get("/api/v1/folders/archive").param("path", path), key))
                    .andExpect(status().isOk()).andReturn().getResponse())).as(path).hasSize(2);
        }
        for (String path : List.of(s3Bucket + "/شرکت نمونه/نیست/", s3Bucket + "/شرکت نمونه/قراردادها/", "nobucket/", "/",
                s3Bucket + "/شرکت نمونه/صورت وضعیت/صورت وضعیت 1.txt")) {
            int status = mockMvc.perform(with(get("/api/v1/folders/archive").param("path", path), key)).andReturn().getResponse().getStatus();
            assertThat(status).as(path).isEqualTo(404);
        }
        mockMvc.perform(with(get("/api/v1/folders/archive"), key)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString("path is required")));
        mockMvc.perform(with(get("/api/v1/folders/archive").param("path", s3Bucket + "/../x/"), key)).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("a file of two formats is there in both, as the S3 listing shows it; two spelled alike never take one name")
    void bothFormats() throws Exception {
        int report = file(contracts, "report.txt", "text");
        jdbc.update("""
                INSERT INTO file_details (file_info_id, external_id, file_name, search_name, file_extension, content_type, version,
                                          version_name, description, search_description, storage_key, file_size, checksum_sha256,
                                          enabled, state, created_at, created_by)
                SELECT file_info_id, gen_random_uuid()::text, file_name, search_name, 'csv', 'text/csv', version, version_name, '', '',
                       storage_key, file_size, checksum_sha256, 1, 0, created_at, created_by
                FROM file_details WHERE file_info_id = ?""", report);
        assertThat(unzip(web(contracts, reader(contracts, "READ"))).keySet())
                .containsExactly("قراردادها/report.csv", "قراردادها/report.txt", "قراردادها/قرارداد اصلی.txt");
    }

    @Test
    @DisplayName("text is compressed and a PDF is passed through, one after the other in one ZIP, each back byte for byte")
    void textIsCompressed() throws Exception {
        String text = "سطر تکراری در گزارش\n".repeat(5_000);
        file(contracts, "a long.txt", text);
        String pdf = "%PDF-1.4\n" + "0 0 0 0 0 0\n".repeat(10_000) + "%%EOF";
        file(contracts, "b long.pdf", pdf);
        file(contracts, "c long.txt", text);
        MockHttpServletResponse answer = web(contracts, reader(contracts, "READ"));
        assertThat(unzip(answer)).containsEntry("قراردادها/a long.txt", text).containsEntry("قراردادها/b long.pdf", pdf)
                .containsEntry("قراردادها/c long.txt", text);
        assertThat(answer.getContentAsByteArray().length).isGreaterThan(pdf.length()).isLessThan(pdf.length() + 20_000);
    }

    @Test
    @DisplayName("names no program may be trusted to write - .., a drive's colon, a control character - are made harmless")
    void unsafeNames() {
        assertThat(FolderArchiveService.safePath("a/../b")).isEqualTo("a/_/b");
        assertThat(FolderArchiveService.safePath("./C:\\x\u0007y")).isEqualTo("_/C__x_y");
        assertThat(FolderArchiveService.safePath("CON/aux.v1/Com1 /console")).isEqualTo("_CON/_aux.v1/Com1_/console");
        assertThat(FolderArchiveService.safePath("a. ./b ")).isEqualTo("a_/b_");
        assertThat(FolderArchiveService.safePath("شرکت نمونه/v1.2 (نهایی)")).isEqualTo("شرکت نمونه/v1.2 (نهایی)");
    }

    @Test
    @DisplayName("a file named as a folder beside it is given another name: both could not be unpacked into one place (issue 182)")
    void aFileNamedAsAFolder() throws Exception {
        file(folder(contracts, "پیوست.txt", null), "inside.txt", "inside");
        file(contracts, "پیوست.txt", "beside");
        assertThat(unzip(web(contracts, admin())).keySet())
                .contains("قراردادها/پیوست.txt/inside.txt", "قراردادها/پیوست (2).txt").doesNotContain("قراردادها/پیوست.txt");
    }

    @Test
    @DisplayName("a file its folder's lists do not show - a controlled document not published yet - is not in it, and not called missing (issue 179)")
    void whatTheFolderDoesNotShow() throws Exception {
        jdbc.update("UPDATE file_info SET search_hidden = TRUE WHERE id = ?", file(contracts, "draft.txt", "draft"));
        MockHttpServletResponse answer = web(contracts, reader(contracts, "READ"));
        assertThat(answer.getHeader("X-Archive-Complete")).isEqualTo("true");
        assertThat(unzip(answer).keySet()).containsExactly("قراردادها/قرارداد اصلی.txt");
    }

    // ------------------------------------------------------------------ for whom

    @Test
    @DisplayName("only what the reader may read: the rest is left out and the ZIP says so, in a note and a header, without naming it")
    void onlyWhatMayBeRead() throws Exception {
        UserDetailsImpl sees = reader(year, "READ");
        MockHttpServletResponse answer = mockMvc.perform(get("/files/folders/{id}/archive", company).with(user(sees)))
                .andExpect(status().isOk()).andExpect(header().string("X-Archive-Complete", "false"))
                .andExpect(header().string("X-Archive-Files", "1")).andReturn().getResponse();
        Map<String, String> held = unzip(answer);
        assertThat(held.keySet()).containsExactly("شرکت نمونه/_INCOMPLETE.txt", "شرکت نمونه/صورت وضعیت/1404/صورت وضعیت 2.txt");
        assertThat(held.get("شرکت نمونه/_INCOMPLETE.txt")).startsWith("\uFEFF").contains("کامل نیست").contains("incomplete")
                .doesNotContain("قرارداد");
    }

    @Test
    @DisplayName("a file given to the reader by itself is in it, and nothing else of its folder")
    void aFileGivenByItself() throws Exception {
        int given = file(contracts, "given.txt", "given");
        flush();
        jdbc.update("""
                INSERT INTO access_share (external_id, file_info_id, user_id, created_at, created_by)
                VALUES (gen_random_uuid()::text, ?, ?, now(), ?)""", given, reader.getId(), adminId);
        assertThat(unzip(web(contracts, principal(PermissionEnum.DOWNLOAD_FILE))).keySet())
                .containsExactly("قراردادها/_INCOMPLETE.txt", "قراردادها/given.txt");
    }

    @Test
    @DisplayName("a folder not seen is a 403, on the page and for a key; one in the recycle bin is not there; the permission is asked")
    void whoIsRefused() throws Exception {
        UserDetailsImpl sees = reader(contracts, "READ");
        mockMvc.perform(get("/files/folders/{id}/archive", statements).with(user(sees))).andExpect(status().isForbidden());
        mockMvc.perform(with(get("/api/v1/folders/{id}/archive", statements), key(contracts + ":READ"))).andExpect(status().isForbidden());
        mockMvc.perform(get("/files/folders/{id}/archive", contracts).with(user(principal(PermissionEnum.FILE_EXPLORER_PAGE))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/folders/{id}/archive", contracts)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/files/folders/{id}/archive", bin()).with(user(admin()))).andExpect(status().isNotFound());
    }

    private static int bin() {
        return com.hnp.filemanagement.folder.domain.Bin.ID;
    }

    // ------------------------------------------------------------------ what is refused before it starts

    @Test
    @DisplayName("too many files, too many bytes, none at all, the root itself: refused with the reason, and nothing recorded")
    void theBounds() throws Exception {
        for (int i = 0; i < 4; i++) {
            file(year, "extra " + i + ".txt", "x" + i);
        }
        flush();
        ApiKeyCreatedDTO key = key(bucket + ":READ");
        mockMvc.perform(with(get("/api/v1/folders/{id}/archive", statements), key)).andExpect(status().isOk());
        refused(company, key, "more than the 6 files");
        String page = mockMvc.perform(get("/files/folders/{id}/archive", company).with(user(admin())).accept(MediaType.TEXT_HTML))
                .andExpect(status().isBadRequest()).andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains("بیش از 6 فایل");

        jdbc.update("UPDATE file_details SET file_size = 1048577 WHERE file_info_id IN (SELECT id FROM file_info WHERE folder_id = ?)", contracts);
        refused(contracts, key, "2 MB together, more than the 1 MB");
        refused(folder(company, "Empty", null), key, "no file you may read");
        mockMvc.perform(get("/files/folders/{id}/archive", folders.findFirstByKind(FolderKind.ROOT).orElseThrow().getId()).with(user(admin())))
                .andExpect(status().isBadRequest());
        downloadRecorder.flush();
        assertThat(recorded(contracts)).isEmpty();
    }

    // ------------------------------------------------------------------ what is recorded

    @Test
    @DisplayName("every file of it is a download on the record, the key beside it - whatever Range the client asks for; a HEAD is none")
    void everyFileIsRecorded() throws Exception {
        ApiKeyCreatedDTO key = key(statements + ":READ");
        mockMvc.perform(with(head("/api/v1/folders/{id}/archive", statements), key)).andExpect(status().isOk())
                .andExpect(header().string("X-Archive-Files", "2")).andExpect(content().bytes(new byte[0]));
        downloadRecorder.flush();
        assertThat(recorded(statements)).isEmpty();

        assertThat(unzip(mockMvc.perform(with(get("/api/v1/folders/{id}/archive", statements), key).header(HttpHeaders.RANGE, "bytes=1-"))
                .andExpect(status().isOk()).andReturn().getResponse())).hasSize(2);
        downloadRecorder.flush();
        assertThat(recorded(statements)).containsExactly("ARCHIVE صورت وضعیت 1.txt v2 key " + key.id());
        assertThat(recorded(year)).containsExactly("ARCHIVE صورت وضعیت 2.txt v1 key " + key.id());
    }

    @Test
    @DisplayName("the explorer offers it to whoever may download, and the channel reads in Persian in the record")
    void theButton() throws Exception {
        String page = mockMvc.perform(get("/files/explorer").with(user(principal(PermissionEnum.FILE_EXPLORER_PAGE, PermissionEnum.DOWNLOAD_FILE))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(page).contains("id=\"folder-archive-link\"").contains("دانلود پوشه (ZIP)").doesNotContain("??");
        assertThat(mockMvc.perform(get("/files/explorer").with(user(principal(PermissionEnum.FILE_EXPLORER_PAGE))))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain("folder-archive-link");
        assertThat(mockMvc.perform(get("/files/downloads").with(user(admin()))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("پوشهٔ ZIP");
    }

    // ------------------------------------------------------------------ fixtures

    private void refused(int folderId, ApiKeyCreatedDTO key, String reason) throws Exception {
        mockMvc.perform(with(get("/api/v1/folders/{id}/archive", folderId), key)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(containsString(reason)));
    }

    private List<String> recorded(int folderId) {
        return jdbc.queryForList("SELECT channel || ' ' || file_name || ' v' || version || ' key ' || COALESCE(api_key_id::text, '-')"
                + " FROM file_download WHERE folder_id = ?", String.class, folderId);
    }

    private MockHttpServletResponse web(int folderId, UserDetailsImpl who) throws Exception {
        ResultActions answer = mockMvc.perform(get("/files/folders/{id}/archive", folderId).with(user(who)));
        return answer.andExpect(status().isOk()).andReturn().getResponse();
    }

    static Map<String, String> unzip(MockHttpServletResponse answer) throws IOException {
        Map<String, String> held = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(answer.getContentAsByteArray()), StandardCharsets.UTF_8)) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                assertThat(held.put(entry.getName(), new String(zip.readAllBytes(), StandardCharsets.UTF_8))).isNull();
            }
        }
        return held;
    }

    private static MockHttpServletRequestBuilder with(MockHttpServletRequestBuilder request, ApiKeyCreatedDTO key) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + key.credential());
    }

    private ApiKeyCreatedDTO key(String... grants) {
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("ERP " + TestData.nextSequence());
        request.setFolderGrants(List.of(grants));
        ApiKeyCreatedDTO key = apiKeys.create(request, adminId);
        flush();
        return key;
    }

    /** The reader, holding this grant and the permission to download. */
    private UserDetailsImpl reader(int folderId, String permission) {
        flush();
        jdbc.update("INSERT INTO user_folder (user_id, folder_id, permission) VALUES (?, ?, ?)", reader.getId(), folderId, permission);
        return principal(PermissionEnum.DOWNLOAD_FILE);
    }

    private UserDetailsImpl principal(PermissionEnum... held) {
        return principal(reader.getId(), held);
    }

    private UserDetailsImpl admin() {
        return principal(adminId, PermissionEnum.ADMIN);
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

    private int folder(int parent, String name, String tagGroup) {
        return folderService.create(parent, name, name, null, tagGroup, adminId).id();
    }

    private int file(int folder, String name, String text) {
        FileInfoDTO request = new FileInfoDTO();
        request.setDescription(name);
        request.setFileNameDescription(name);
        request.setFolderId(folder);
        request.setMultipartFile(new MockMultipartFile("file", name, "text/plain", text.getBytes(StandardCharsets.UTF_8)));
        int id = fileService.createNewFile(request, adminId, FileService.PRIVATE).getFileInfoId();
        flush();
        return id;
    }

    private void version(int fileId, String title, int version, String text) {
        FileUploadDTO request = new FileUploadDTO();
        request.setFileId(fileId);
        request.setFileName(title);
        request.setFileNameWithoutExtension(title);
        request.setVersion(version);
        request.setType("version");
        request.setFileDetailsDescription("v" + version);
        request.setMultipartFile(new MockMultipartFile("file", title + ".txt", "text/plain", text.getBytes(StandardCharsets.UTF_8)));
        fileService.createNewFileDetails(request, adminId);
        flush();
    }

    private void flush() {
        entityManager.flush();
        entityManager.clear();
    }
}

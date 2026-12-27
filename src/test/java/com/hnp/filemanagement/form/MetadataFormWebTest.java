package com.hnp.filemanagement.form;

import com.hnp.filemanagement.folder.domain.FolderClassAssignment;
import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.folder.domain.FolderMetadataService;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.form.MetadataFormSettings.Row;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.metadata.MetadataPrecondition;
import com.hnp.filemanagement.support.ClassFixture;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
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
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Metadata forms over HTTP: API v1 as an integration calls it, and the pages - the definition, the upload, the file, the records. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true", "filemanagement.content-search.enabled=true"})
@ExtendWith(OutputCaptureExtension.class)
class MetadataFormWebTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private MetadataFormSettings settings;
    @Autowired
    private FolderMetadataService folderMetadataService;
    @Autowired
    private ApiKeyService apiKeyService;
    @Autowired
    private FolderService folderService;
    @Autowired
    private FolderClassService folderClassService;
    @Autowired
    private FolderClassAssignment assignment;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbc;

    private int adminId;
    private ClassFixture.Classes classes;
    private ClassFixture.Contract contract;
    private ClassFixture.Contract other;
    private ApiKeyCreatedDTO key;

    @BeforeEach
    void setUp() {
        User admin = TestData.user();
        admin.getRoles().add(roleRepository.save(TestData.role("ADMIN")));
        adminId = userRepository.save(admin).getId();
        classes = ClassFixture.classes(folderClassService, adminId);
        ClassFixture.Root root = ClassFixture.root(folderService, folderRepository, assignment, classes, adminId);
        ClassFixture.Company company = ClassFixture.company(folderService, folderRepository, root, "A1", adminId, "C1", "C2");
        contract = company.contracts().get(0);
        other = company.contracts().get(1);
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("forms " + TestData.nextSequence());
        request.setFolderGrants(List.of(contract.id() + ":WRITE"));
        key = apiKeyService.create(request, adminId);
        settings.save(classes.documents(), FormTarget.FILE, FormMode.REQUIRE, List.of(
                new Row("kind", "نوع سند", "CHOICE", true, "", "", "", "اصل\nکپی"),
                new Row("end_date", "تاریخ پایان", "DATE", false, "", "", "", ""),
                new Row("amount", "مبلغ", "NUMBER", false, "", "0", "", "")), adminId);
        settings.save(classes.contract(), FormTarget.FOLDER, FormMode.WARN, List.of(
                new Row("party", "طرف قرارداد", "TEXT", true, "", "", "", ""),
                new Row("end_date", "تاریخ پایان", "DATE", true, "", "", "", ""),
                new Row("active", "جاری", "BOOLEAN", false, "", "", "", "")), adminId);
        entityManager.flush();
    }

    // ------------------------------------------------------------------ API v1

    @Test
    @DisplayName("v1 refuses what does not fit with every field at fault in 'fields', and never the value; what fits is stored typed")
    void theApiRefuses(CapturedOutput output) throws Exception {
        String refused = body(mockMvc.perform(withKey(upload("/api/v1/files", "{\"kind\":\"private-77\",\"amount\":\"private-77\"}"))), 400);
        assertThat((List<String>) JsonPath.read(refused, "$.fields[*].key")).containsExactly("kind", "amount");
        assertThat((String) JsonPath.read(refused, "$.fields[0].problem")).isEqualTo("NOT_CHOICE");
        assertThat((String) JsonPath.read(refused, "$.title")).isEqualTo("MetadataFormException");
        assertThat(refused).doesNotContain("private-77");

        String stored = body(mockMvc.perform(withKey(upload("/api/v1/files", "{\"kind\":\"اصل\",\"amount\":\"1500\",\"code\":\"private-77\"}"))), 200);
        assertThat((Integer) JsonPath.read(stored, "$.metadata.amount")).isEqualTo(1500);

        String path = "/api/v1/files/file-info/" + JsonPath.read(stored, "$.fileExternalId") + "/metadata";
        String patched = body(mockMvc.perform(withKey(json(patch(path), "{\"end_date\":\"2027-01-10\",\"code\":null}"))), 200);
        assertThat((Object) JsonPath.read(patched, "$.metadata")).hasToString("{kind=اصل, amount=1500, end_date=2027-01-10}");
        assertThat((String) JsonPath.read(body(mockMvc.perform(withKey(json(patch(path), "{\"kind\":null}"))), 400), "$.fields[0].problem"))
                .isEqualTo("REQUIRED");
        body(mockMvc.perform(withKey(json(patch(path), "{\"amount\":1}").header(HttpHeaders.IF_MATCH, "\"stale\""))), 412);
        body(mockMvc.perform(withKey(patch(path))), 400);
        String revision = "/api/v1/files/file-details/" + JsonPath.read(stored, "$.fileDetailsExternalId") + "/metadata";
        body(mockMvc.perform(withKey(json(patch(revision), "{\"amount\":2}"))), 200);
        body(mockMvc.perform(withKey(json(patch("/api/v1/folders/" + contract.id() + "/metadata"), "{\"party\":\"نفت\"}"))), 200);
        body(mockMvc.perform(withKey(json(patch("/api/v1/folders/" + other.id() + "/metadata"), "{\"party\":\"نفت\"}"))), 403);

        String found = body(mockMvc.perform(withKey(get("/api/v1/files/search")
                .param("metadataRange", "{\"end_date\":{\"from\":\"2027-01-01\",\"to\":\"2027-01-31\"},\"amount\":{\"from\":2}}"))), 200);
        assertThat((List<?>) JsonPath.read(found, "$.items")).hasSize(1);
        body(mockMvc.perform(withKey(get("/api/v1/files/search").param("metadataRange", "{\"a\":{\"from\":\"private-77\"}}"))), 400);
        assertThat(output.getAll()).as("a value, anywhere in the log").doesNotContain("private-77");
    }

    @Test
    @DisplayName("a program reads the forms, the ones a folder follows, and what does not fit")
    void theApiReads() throws Exception {
        String inFolder = body(mockMvc.perform(withKey(get("/api/v1/folders/" + contract.documentsId() + "/metadata-form"))), 200);
        assertThat((String) JsonPath.read(inFolder, "$.files.mode")).isEqualTo("REQUIRE");
        assertThat((List<String>) JsonPath.read(inFolder, "$.files.fields[0].options")).containsExactly("اصل", "کپی");
        assertThat((Object) JsonPath.read(inFolder, "$.folder")).isNull();
        body(mockMvc.perform(withKey(get("/api/v1/folders/" + other.id() + "/metadata-form"))), 403);
        String name = JsonPath.read(inFolder, "$.files.folderClass");
        assertThat((List<String>) JsonPath.read(body(mockMvc.perform(withKey(get("/api/v1/metadata-forms"))), 200), "$[*].folderClass")).contains(name);

        String contractClass = JsonPath.read(body(mockMvc.perform(withKey(get("/api/v1/folders/" + contract.id() + "/metadata-form"))), 200), "$.folder.folderClass");
        String defects = body(mockMvc.perform(withKey(get("/api/v1/metadata-forms/" + contractClass + "/folder/defects"))), 200);
        assertThat((List<String>) JsonPath.read(defects, "$.items[*].id")).as("only what the key may read").containsExactly(String.valueOf(contract.id()));
        assertThat((List<String>) JsonPath.read(defects, "$.items[0].folderTrail")).as("the folders above it, not itself")
                .isNotEmpty().doesNotContain((String) JsonPath.read(defects, "$.items[0].name"));
        assertThat((List<String>) JsonPath.read(defects, "$.items[0].problems[*].problem")).containsExactly("REQUIRED", "REQUIRED");
        body(mockMvc.perform(withKey(get("/api/v1/metadata-forms/" + contractClass + "/file/defects"))), 404);
        body(mockMvc.perform(withKey(get("/api/v1/metadata-forms/" + contractClass + "/x/defects"))), 400);
    }

    // ------------------------------------------------------------------ the pages

    @Test
    @DisplayName("the definition page saves a form, shows it again with Jalali days, says what is refused and keeps what was typed")
    void theDefinitionPage() throws Exception {
        String url = "/settings/folder-classes/" + classes.statement() + "/forms";
        assertThat(page(mockMvc.perform(get(url).with(user(person(PermissionEnum.FOLDER_CLASSES_PAGE)))), 200))
                .contains("هنوز فرمی تعریف نشده است", "form-FILE", "form-FOLDER").doesNotContain("btn-outline-secondary add-metadata-field");
        mockMvc.perform(define(url + "/FILE", "WARN", "1405/01/01", "یک، دو,سه\nچهار"));
        MetadataForm saved = settings.one(classes.statement(), FormTarget.FILE).orElseThrow();
        assertThat(saved.fields()).extracting(field -> field.key() + field.min() + field.options())
                .containsExactly("day2026-03-21[]", "sort" + null + "[یک، دو,سه, چهار]");
        assertThat(saved.fields().get(1).options()).as("a comma is no end of an option").hasSize(2);
        assertThat(page(mockMvc.perform(get(url).with(user(admin()))), 200)).contains("۱۴۰۵/۰۱/۰۱", "یک، دو,سه", "btn-outline-secondary add-metadata-field");

        String refused = page(mockMvc.perform(define(url + "/FILE", "WARN", "1405/13/01", "الف")), 200);
        assertThat(refused).contains("حداقل یا حداکثر «روز» درست نیست", "1405/13/01");
        assertThat(mockMvc.perform(post(url + "/FILE").with(user(person(PermissionEnum.FOLDER_CLASSES_PAGE))).with(csrf()))
                .andReturn().getResponse().getStatus()).isEqualTo(403);
        mockMvc.perform(post(url + "/FILE/delete").with(user(admin())).with(csrf()));
        assertThat(settings.one(classes.statement(), FormTarget.FILE)).isEmpty();
        page(mockMvc.perform(get("/settings/folder-classes/99999999/forms").with(user(admin())).accept(MediaType.TEXT_HTML)), 404);
        assertThat(page(mockMvc.perform(get("/settings/folder-classes").with(user(admin()))), 200)).contains(url);
    }

    @Test
    @DisplayName("the upload page asks the folder's form, and a refusal names every field in Persian; the file's pages show it by title")
    void uploadAndEdit() throws Exception {
        assertThat(page(mockMvc.perform(get("/files/create").with(user(admin()))), 200)).contains("/resource/folders/0/metadata-form", "upload-folder");
        assertThat(body(mockMvc.perform(get("/resource/folders/" + contract.documentsId() + "/metadata-form")
                .with(user(person(PermissionEnum.REST_GET_FOLDER_CONTENT)))), 200)).contains("نوع سند");

        String refused = page(mockMvc.perform(uploadPage("{\"amount\":-1,\"end_date\":\"x\"}")), 200);
        assertThat(refused).contains("متادیتا با فرم این پوشه نمی‌خواند: «نوع سند» الزامی است؛ «تاریخ پایان» باید تاریخ باشد، مثل ۱۴۰۵/۱۰/۰۵؛ «مبلغ» نباید کمتر از 0 باشد");
        page(mockMvc.perform(uploadPage("{\"kind\":\"اصل\",\"end_date\":\"2026-12-26\",\"amount\":\"2500000\"}")), 200);
        entityManager.flush();
        int file = jdbc.queryForObject("SELECT id FROM file_info WHERE folder_id = ?", Integer.class, contract.documentsId());
        int details = jdbc.queryForObject("SELECT id FROM file_details WHERE file_info_id = ?", Integer.class, file);
        String shown = page(mockMvc.perform(get("/files/file-info/" + file).with(user(admin()))), 200);
        assertThat(shown).contains("نوع سند", "۱۴۰۵/۱۰/۰۵", "2,500,000")
                .as("the form's table alone, not the plain one with the keys beside it").doesNotContain("metadata-defects", ">end_date<");
        assertThat(page(mockMvc.perform(get("/files/file-info/" + file + "/metadata").with(user(admin()))), 200)).contains("data-form=\"{&quot;folderClass");
        assertThat(page(mockMvc.perform(get("/files/file-info/" + file + "/file-details/create").param("type", "version")
                .param("id", String.valueOf(details)).param("version-number", "1").with(user(admin()))), 200))
                .as("a new version starts from what the file holds").contains("2026-12-26");
        jdbc.update("UPDATE file_details SET metadata = '{\"kind\": \"نامه\"}' WHERE id = ?", details);
        entityManager.clear();
        assertThat(page(mockMvc.perform(get("/files/file-info/" + file).with(user(admin()))), 200))
                .contains("metadata-defects", "«نوع سند» باید یکی از این‌ها باشد: اصل، کپی");
        assertThat(page(mockMvc.perform(get("/files/folders/" + contract.id() + "/metadata").with(user(admin()))), 200))
                .contains("metadata-defects", "«طرف قرارداد» الزامی است");
    }

    @Test
    @DisplayName("the records page lists a class by its form's fields, narrowed and by page, and as Excel - formulas written as text")
    void theRecords(CapturedOutput output) throws Exception {
        folderMetadataService.replace(contract.id(), "{\"party\":\"=SUM(1) secret-party\",\"end_date\":\"2026-12-26\",\"active\":true}",
                new MetadataPrecondition(null, null), adminId);
        entityManager.flush();
        String form = classes.contract() + "-FOLDER";
        String all = page(mockMvc.perform(records("").param("form", form)), 200);
        assertThat(all).contains("طرف قرارداد", "secret-party", "۱۴۰۵/۱۰/۰۵", "بله", "«طرف قرارداد» الزامی است");
        assertThat(page(mockMvc.perform(records("").param("form", form).param("defective", "1")), 200)).doesNotContain("secret-party");
        assertThat(page(mockMvc.perform(records("").param("form", form).param("metadataText", "{\"party\":\"secret-pa\"}")
                .param("metadata", "{\"active\":true}").param("metadataRange", "{\"end_date\":{\"to\":\"1405/10/05\"}}")), 200))
                .contains("۱۴۰۵/۱۰/۰۵").doesNotContain("«طرف قرارداد» الزامی است");
        assertThat(page(mockMvc.perform(records("").param("form", form).param("metadataRange", "{\"end_date\":{\"to\":\"soon\"}}")), 200))
                .contains("بازهٔ «end_date» درست نیست");
        page(mockMvc.perform(records("")), 200);
        page(mockMvc.perform(records("").param("form", "x").accept(MediaType.TEXT_HTML)), 404);
        assertThat(mockMvc.perform(get("/files/metadata-records").with(user(person(PermissionEnum.FILE_INFO_PAGE))))
                .andReturn().getResponse().getStatus()).isEqualTo(403);

        byte[] excel = mockMvc.perform(records("/excel").param("form", form)).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(excel))) {
            assertThat(workbook.getSheetAt(0).getLastRowNum()).isEqualTo(2);
            assertThat(workbook.getSheetAt(0).getRow(0).getCell(2).getStringCellValue()).isEqualTo("طرف قرارداد");
            assertThat(workbook.getSheetAt(0).getRow(2).getCell(2).getStringCellValue()).doesNotStartWith("=").contains("secret-party");
        }
        assertThat(output.getAll()).as("what was looked for, anywhere in the log").doesNotContain("secret-pa");
    }

    @Test
    @DisplayName("the search page asks ranges, and keeps them in its links")
    void theSearchPage() throws Exception {
        assertThat(page(mockMvc.perform(get("/files/content-search").with(user(admin()))
                .param("metadataRange", "{\"end_date\":{\"from\":\"1405/01/01\"}}").param("folderMetadataRange", "{\"amount\":{\"to\":5}}")), 200))
                .contains("metadataRanges(", "content-search-empty");
    }

    // ------------------------------------------------------------------ helpers

    private MockHttpServletRequestBuilder records(String path) {
        return get("/files/metadata-records" + path).with(user(person(PermissionEnum.METADATA_RECORDS_PAGE)));
    }

    private MockHttpServletRequestBuilder define(String url, String mode, String min, String options) {
        return post(url).param("mode", mode).param("fieldKey", "day", "sort", "").param("fieldTitle", "روز", "نوع", "")
                .param("fieldType", "DATE", "CHOICE", "TEXT").param("fieldRequired", "true", "false", "false")
                .param("fieldPattern", "", "", "").param("fieldMin", min, "", "").param("fieldMax", "", "", "")
                .param("fieldOptions", "", options, "").with(user(admin())).with(csrf()).accept(MediaType.TEXT_HTML);
    }

    private MockMultipartHttpServletRequestBuilder upload(String url, String metadata) {
        String name = "f" + TestData.nextSequence() + ".txt";
        return (MockMultipartHttpServletRequestBuilder) multipart(url)
                .file(new MockMultipartFile("multipartFile", name, "text/plain", name.getBytes(StandardCharsets.UTF_8)))
                .param("description", "forms").param("folderId", String.valueOf(contract.documentsId()))
                .param("metadata", metadata).accept(MediaType.APPLICATION_JSON);
    }

    private MockMultipartHttpServletRequestBuilder uploadPage(String metadata) {
        return (MockMultipartHttpServletRequestBuilder) upload("/files", metadata).param("fileName", "سند" + TestData.nextSequence())
                .with(user(admin())).with(csrf()).accept(MediaType.TEXT_HTML);
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body.getBytes(StandardCharsets.UTF_8)).accept(MediaType.APPLICATION_JSON);
    }

    private <B extends org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder<B>> B withKey(B request) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + key.credential());
    }

    private static String body(ResultActions result, int status) throws Exception {
        return page(result, status);
    }

    private static String page(ResultActions result, int status) throws Exception {
        MockHttpServletResponse response = result.andReturn().getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as(body.length() > 800 ? body.substring(0, 800) : body).isEqualTo(status);
        return body;
    }

    private UserDetailsImpl admin() {
        return person(PermissionEnum.ADMIN);
    }

    private UserDetailsImpl person(PermissionEnum... permissions) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(adminId);
        principal.setUsername("person" + adminId);
        principal.setPassword("irrelevant");
        principal.setEnabled(1);
        principal.setState(0);
        principal.setLoginType(0);
        principal.setPermissions(List.of(permissions));
        return principal;
    }
}

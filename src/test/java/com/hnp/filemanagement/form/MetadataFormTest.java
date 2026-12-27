package com.hnp.filemanagement.form;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileMetadataService;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.file.domain.MetadataSearchService;
import com.hnp.filemanagement.folder.domain.FolderClassAssignment;
import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.folder.domain.FolderMetadataService;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.UserFolderGrant;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.form.MetadataFormSettings.Row;
import com.hnp.filemanagement.form.MetadataRecords.Asked;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.metadata.FormDefect;
import com.hnp.filemanagement.shared.metadata.MetadataFormException;
import com.hnp.filemanagement.shared.metadata.MetadataPrecondition;
import com.hnp.filemanagement.support.ClassFixture;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Metadata forms where they are used: which form a file and a folder follow, what is refused and what only listed, a
 * change of one key, the search by range, and the list of a class's documents - over companies and their contracts
 * ({@link ClassFixture}).
 */
@ServiceIntegrationTest
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true", "filemanagement.folders.max-depth=8"})
class MetadataFormTest extends DatabaseSupport {

    private static final MetadataPrecondition ANY = new MetadataPrecondition(null, null);

    @Autowired
    private MetadataFormSettings settings;
    @Autowired
    private MetadataForms forms;
    @Autowired
    private MetadataRecords records;
    @Autowired
    private FileService fileService;
    @Autowired
    private FileMetadataService fileMetadataService;
    @Autowired
    private FolderMetadataService folderMetadataService;
    @Autowired
    private MetadataSearchService search;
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
    private User reader;
    private ClassFixture.Classes classes;
    private ClassFixture.Contract first;
    private ClassFixture.Contract second;
    private String run;

    @BeforeEach
    void setUp() {
        User admin = TestData.user();
        admin.getRoles().add(roleRepository.save(TestData.role("ADMIN")));
        adminId = userRepository.save(admin).getId();
        classes = ClassFixture.classes(folderClassService, adminId);
        ClassFixture.Root root = ClassFixture.root(folderService, folderRepository, assignment, classes, adminId);
        ClassFixture.Company company = ClassFixture.company(folderService, folderRepository, root, "A1", adminId, "C1", "C2");
        first = company.contracts().get(0);
        second = company.contracts().get(1);
        reader = TestData.user();
        reader.setFolderGrants(new ArrayList<>(List.of(new UserFolderGrant(reader,
                folderRepository.findById(first.id()).orElseThrow(), FolderPermission.WRITE))));
        reader = userRepository.save(reader);
        run = "run" + TestData.nextSequence();
        entityManager.flush();
    }

    // ------------------------------------------------------------------ which form

    @Test
    @DisplayName("a file follows the nearest class with a form, whole: never two forms added up; a switched-off one is passed over; 'no form' ends it")
    void theNearest() {
        define(classes.contract(), FormTarget.FILE, FormMode.WARN, text("contract_key", false));
        assertThat(formOf(first.documentsId())).isEqualTo("contract_key");
        assertThat(formOf(first.id())).isEqualTo("contract_key");
        assertThat(formOf(folderRepository.findById(first.id()).orElseThrow().getParent().getId())).isNull();

        define(classes.documents(), FormTarget.FILE, FormMode.REQUIRE, text("document_key", false));
        assertThat(formOf(first.documentsId())).isEqualTo("document_key");
        assertThat(formOf(first.contractStateId())).isEqualTo("contract_key");

        define(classes.documents(), FormTarget.FILE, FormMode.OFF, text("document_key", false));
        assertThat(formOf(first.documentsId())).isEqualTo("contract_key");
        settings.save(classes.documents(), FormTarget.FILE, FormMode.NONE, List.of(), adminId);
        assertThat(formOf(first.documentsId())).isNull();
        settings.delete(classes.documents(), FormTarget.FILE, adminId);
        assertThat(formOf(first.documentsId())).isEqualTo("contract_key");
    }

    @Test
    @DisplayName("a folder's form is of the folders of the class alone, and a file's never of a folder")
    void ofTheFolderAlone() {
        define(classes.contract(), FormTarget.FOLDER, FormMode.REQUIRE, text("contract_no", true));
        assertThat(forms.ofFolder(first.id())).isPresent();
        assertThat(forms.ofFolder(first.documentsId())).isEmpty();
        assertThat(forms.ofFilesIn(first.id())).isEmpty();
        upload(first.documentsId(), null);
    }

    // ------------------------------------------------------------------ what is refused

    @Test
    @DisplayName("a compulsory form refuses an upload whole, naming every field; what fits is stored in the form's shape")
    void compulsory() {
        defineDocument(FormMode.REQUIRE);
        int files = count("file_info");
        assertThatThrownBy(() -> upload(first.documentsId(), "{\"kind\":\"x\",\"amount\":\"abc\"}"))
                .isInstanceOfSatisfying(MetadataFormException.class, refused -> assertThat(refused.defects())
                        .extracting(FormDefect::key).containsExactly("kind", "amount", "end_date"));
        assertThatThrownBy(() -> upload(first.documentsId(), null)).isInstanceOf(MetadataFormException.class);
        assertThat(count("file_info")).isEqualTo(files);

        FileDetailsDTO stored = upload(first.documentsId(), "{\"kind\":\"اصل\",\"amount\":\"۱,۵۰۰\",\"end_date\":\"۱۴۰۵/۱۰/۰۵\",\"free\":[1]}");
        assertThat(metadataOf(stored.getId())).isEqualTo("{\"free\": [1], \"kind\": \"اصل\", \"amount\": 1500, \"end_date\": \"2026-12-26\"}");
        assertThat(jdbc.queryForList("SELECT field_key || '=' || coalesce(number_value::text, date_value::text) FROM file_metadata_value"
                + " WHERE file_details_id = ? ORDER BY 1", String.class, stored.getId())).containsExactly("amount=1500", "end_date=2026-12-26");
    }

    @Test
    @DisplayName("a form that only warns takes everything; what does not fit is listed, with why")
    void onlyWarns() {
        defineDocument(FormMode.WARN);
        FileDetailsDTO bad = upload(first.documentsId(), "{\"kind\":\"x\"}");
        FileDetailsDTO good = upload(first.documentsId(), "{\"kind\":\"اصل\",\"end_date\":\"2026-12-26\"}");
        assertThat(names(classes.documents(), FormTarget.FILE, Asked.DEFECTIVE, adminId)).containsExactly(bad.getFileInfoId());
        assertThat(names(classes.documents(), FormTarget.FILE, new Asked(null, null, null, false), adminId))
                .containsExactly(good.getFileInfoId(), bad.getFileInfoId());
        assertThat(page(classes.documents(), FormTarget.FILE, Asked.DEFECTIVE, adminId).items().getFirst().defects())
                .extracting(FormDefect::key).containsExactly("kind", "end_date");
    }

    @Test
    @DisplayName("a new version is judged by the document it ends up with: inherited, or sent")
    void versions() {
        FileDetailsDTO before = upload(first.documentsId(), "{\"kind\":\"اصل\"}");
        defineDocument(FormMode.REQUIRE);
        assertThatThrownBy(() -> version(before, 2, null)).isInstanceOf(MetadataFormException.class);
        version(before, 2, "{\"kind\":\"کپی\",\"end_date\":\"2026-12-26\"}");
        version(before, 3, null);
        assertThat(fileMetadataService.ofFile(before.getFileInfoId(), adminId).tree().get("kind").stringValue()).isEqualTo("کپی");
    }

    @Test
    @DisplayName("PATCH changes the keys sent and no other, and is refused for those alone - an old document is put right key by key")
    void oneKeyAtATime() {
        FileDetailsDTO file = upload(first.documentsId(), "{\"free\":{\"a\":1,\"b\":2},\"gone\":1}");
        defineDocument(FormMode.REQUIRE);
        fileMetadataService.patchOnFile(file.getFileInfoId(), "{\"kind\":\"اصل\",\"gone\":null,\"free\":{\"b\":3}}", ANY, adminId);
        assertThat(metadataOf(file.getId())).isEqualTo("{\"free\": {\"a\": 1, \"b\": 3}, \"kind\": \"اصل\"}");
        assertThatThrownBy(() -> fileMetadataService.patchOnFile(file.getFileInfoId(), "{\"amount\":-5}", ANY, adminId))
                .isInstanceOfSatisfying(MetadataFormException.class, refused -> assertThat(refused.defects())
                        .extracting(FormDefect::key).containsExactly("amount"));
        assertThatThrownBy(() -> fileMetadataService.patchOnFile(file.getFileInfoId(), "{\"kind\":null}", ANY, adminId))
                .isInstanceOf(MetadataFormException.class);
        assertThatThrownBy(() -> fileMetadataService.replaceOnFile(file.getFileInfoId(), "{\"kind\":\"اصل\"}", ANY, adminId))
                .isInstanceOf(MetadataFormException.class);
        fileMetadataService.patchOnRevision(file.getId(), "{\"end_date\":\"2027-01-01\"}", ANY, adminId);
        fileMetadataService.replaceOnFile(file.getFileInfoId(), "{\"kind\":\"اصل\",\"end_date\":\"2027-01-01\"}", ANY, adminId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_history WHERE file_info_id = ? AND event = 'METADATA_CHANGED'",
                Integer.class, file.getFileInfoId())).isEqualTo(3);
    }

    @Test
    @DisplayName("a folder is made without its document, and its document is held to the form")
    void aFoldersDocument() {
        defineContract(FormMode.REQUIRE);
        int made = folderService.create(folderRepository.findById(first.id()).orElseThrow().getParent().getId(), "C3", "C3", null, null,
                adminId).id();
        assertThatThrownBy(() -> folderMetadataService.replace(made, "{\"party\":\"نفت\"}", ANY, adminId))
                .isInstanceOf(MetadataFormException.class);
        folderMetadataService.patch(made, "{\"party\":\"نفت\"}", ANY, adminId);
        folderMetadataService.replace(made, "{\"contract_no\":\"C-3\",\"end_date\":\"۱۴۰۵/۱۲/۰۱\"}", ANY, adminId);
        assertThat(folderMetadataService.of(made, adminId).tree().toString()).isEqualTo("{\"end_date\":\"2027-02-20\",\"contract_no\":\"C-3\"}");
    }

    // ------------------------------------------------------------------ searching

    @Test
    @DisplayName("documents are found by a range of numbers or days - whatever wrote them, form or not - and only by who may read them")
    void ranges() {
        folder(first, "{\"run\":\"" + run + "\",\"end_date\":\"2027-01-10\",\"amount\":5000}");
        folder(second, "{\"run\":\"" + run + "\",\"end_date\":\"2027-06-01\",\"amount\":\"900\"}");
        String soon = "{\"end_date\":{\"from\":\"۱۴۰۵/۱۰/۰۵\",\"to\":\"2027-02-26\"}}";
        assertThat(foldersFound("{\"run\":\"" + run + "\"}", soon, adminId)).containsExactly(first.id());
        assertThat(foldersFound("{\"run\":\"" + run + "\"}", "{\"amount\":{\"to\":900}}", adminId)).containsExactly(second.id());
        assertThat(foldersFound("{\"run\":\"" + run + "\"}", "{\"amount\":{\"from\":100}}", adminId)).containsExactly(second.id(), first.id());
        assertThat(foldersFound("{\"run\":\"" + run + "\"}", "{\"amount\":{\"from\":100}}", reader.getId())).containsExactly(first.id());

        FileDetailsDTO inFirst = upload(first.documentsId(), "{\"page\":3}");
        upload(second.documentsId(), "{\"page\":3}");
        assertThat(search.files(null, "{\"run\":\"" + run + "\"}", "{\"page\":{\"from\":3,\"to\":3}}", soon, 0, 50, adminId).items())
                .extracting(hit -> hit.fileId()).containsExactly(inFirst.getFileInfoId());

        folder(first, "{\"run\":\"" + run + "\"}");
        assertThat(foldersFound("{\"run\":\"" + run + "\"}", soon, adminId)).as("the columns follow the document").isEmpty();
    }

    @Test
    @DisplayName("a range that is none is refused by its key")
    void rangesRefused() {
        for (String bad : List.of("{\"a\":5}", "{\"a\":{}}", "{\"a\":{\"from\":5,\"to\":4}}", "{\"a\":{\"from\":1,\"to\":\"2026-01-01\"}}",
                "{\"a\":{\"from\":\"soon\"}}", "{\"a\":{\"above\":1}}", "{\"a\":{\"from\":true}}")) {
            assertThatThrownBy(() -> search.folders(null, bad, 0, 10, adminId)).as(bad).isInstanceOf(InvalidDataException.class);
        }
        assertThatThrownBy(() -> search.folders(null, "{}", 0, 10, adminId)).isInstanceOf(InvalidDataException.class);
    }

    @Test
    @DisplayName("a class's records: by part of a text, a choice, a range; the files below it but those a nearer form takes; in the reader's scope")
    void theRecords() {
        defineContract(FormMode.WARN);
        folder(first, "{\"contract_no\":\"C-1\",\"party\":\"شركت نفت\",\"end_date\":\"2027-01-10\"}");
        folder(second, "{\"contract_no\":\"C-2\",\"party\":\"گاز\"}");
        assertThat(names(classes.contract(), FormTarget.FOLDER, new Asked(null, "{\"party\":\"کت نف\"}", null, false), adminId))
                .containsExactly(first.id());
        assertThat(names(classes.contract(), FormTarget.FOLDER, new Asked("{\"contract_no\":\"C-2\"}", null, null, false), adminId))
                .containsExactly(second.id());
        assertThat(names(classes.contract(), FormTarget.FOLDER, new Asked(null, "{\"party\":\"%\"}", null, false), adminId)).isEmpty();
        assertThat(names(classes.contract(), FormTarget.FOLDER, new Asked(null, null, "{\"end_date\":{\"from\":\"2027-01-01\"}}", false), adminId))
                .containsExactly(first.id());
        assertThat(names(classes.contract(), FormTarget.FOLDER, Asked.DEFECTIVE, adminId)).containsExactly(second.id());
        assertThat(names(classes.contract(), FormTarget.FOLDER, new Asked(null, null, null, false), reader.getId())).containsExactly(first.id());
        assertThat(page(classes.contract(), FormTarget.FOLDER, Asked.DEFECTIVE, adminId).items().getFirst().trail()).contains("A1");

        define(classes.contract(), FormTarget.FILE, FormMode.WARN, text("contract_key", true));
        defineDocument(FormMode.WARN);
        FileDetailsDTO below = upload(statement(first), null);
        FileDetailsDTO nearer = upload(first.documentsId(), null);
        assertThat(names(classes.contract(), FormTarget.FILE, Asked.DEFECTIVE, reader.getId())).containsExactly(below.getFileInfoId());
        assertThat(names(classes.documents(), FormTarget.FILE, Asked.DEFECTIVE, reader.getId())).containsExactly(nearer.getFileInfoId());
        FileDetailsDTO elsewhere = upload(second.documentsId(), null);
        assertThat(names(classes.documents(), FormTarget.FILE, Asked.DEFECTIVE, reader.getId())).doesNotContain(elsewhere.getFileInfoId());
    }

    // ------------------------------------------------------------------ defining

    @Test
    @DisplayName("a definition that says nothing sure is refused, and the form there was stays")
    void definitionsRefused() {
        defineContract(FormMode.WARN);
        for (Row bad : List.of(row("a b", "عنوان", "TEXT"), row("", "عنوان", "TEXT"), row("key", "", "TEXT"), row("key", "عنوان", "MONEY"),
                new Row("k", "ک", "NUMBER", false, "", "5", "4", ""), new Row("k", "ک", "DATE", false, "", "1405/13/01", "", ""),
                new Row("k", "ک", "TEXT", false, "", "-1", "", ""), new Row("k", "ک", "CHOICE", false, "", "", "", " \n "),
                new Row("k", "ک", "TEXT", false, "(", "", "", ""), new Row("k", "ک", "TEXT", false, "a{1000}", "", "", ""))) {
            assertThatThrownBy(() -> settings.save(classes.contract(), FormTarget.FOLDER, FormMode.WARN, List.of(bad), adminId))
                    .as(bad.toString()).isInstanceOfSatisfying(InvalidDataException.class,
                            refused -> assertThat(refused.getMessageCode()).hasValueSatisfying(code -> assertThat(code).startsWith("metadataForm.invalid.")));
        }
        assertThatThrownBy(() -> settings.save(classes.contract(), FormTarget.FOLDER, FormMode.WARN,
                List.of(row("key", "یک", "TEXT"), row("KEY", "دو", "TEXT")), adminId)).isInstanceOf(InvalidDataException.class);
        assertThatThrownBy(() -> settings.save(classes.contract(), FormTarget.FOLDER, FormMode.REQUIRE, List.of(), adminId))
                .isInstanceOf(InvalidDataException.class);
        assertThatThrownBy(() -> settings.save(classes.contract(), FormTarget.FOLDER, FormMode.NONE, List.of(), adminId))
                .isInstanceOf(InvalidDataException.class);
        assertThat(settings.one(classes.contract(), FormTarget.FOLDER).orElseThrow().fields()).hasSize(4);
    }

    @Test
    @DisplayName("a class deleted takes its forms; saving one is in the action history")
    void withTheClass() {
        int id = folderClassService.create(ClassFixture.definition("lone" + TestData.nextSequence(), "تنها", false, "NONE", null, List.of()), adminId);
        define(id, FormTarget.FILE, FormMode.WARN, text("k", false));
        entityManager.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM action_history WHERE entity_id = ? AND description LIKE 'metadata form of folder class%'",
                Integer.class, id)).isEqualTo(1);
        folderClassService.delete(id, adminId);
        entityManager.flush();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM metadata_form WHERE class_id = ?", Integer.class, id)).isZero();
    }

    // ------------------------------------------------------------------ helpers

    private void defineContract(FormMode mode) {
        define(classes.contract(), FormTarget.FOLDER, mode, new Row("contract_no", "شماره قرارداد", "TEXT", true, "C-[0-9]+", "", "", ""),
                row("party", "طرف قرارداد", "TEXT"), new Row("end_date", "تاریخ پایان", "DATE", true, "", "", "", ""),
                new Row("amount", "مبلغ", "NUMBER", false, "", "0", "", ""));
    }

    private void defineDocument(FormMode mode) {
        define(classes.documents(), FormTarget.FILE, mode, new Row("kind", "نوع", "CHOICE", true, "", "", "", "اصل\nکپی\n"),
                new Row("amount", "مبلغ", "NUMBER", false, "", "0", "", ""), new Row("end_date", "پایان", "DATE", true, "", "", "", ""));
    }

    private void define(int classId, FormTarget target, FormMode mode, Row... rows) {
        settings.save(classId, target, mode, List.of(rows), adminId);
    }

    private static Row row(String key, String title, String type) {
        return new Row(key, title, type, false, "", "", "", "");
    }

    private static Row text(String key, boolean required) {
        return new Row(key, key, "TEXT", required, "", "", "", "");
    }

    private String formOf(int folderId) {
        return forms.ofFilesIn(folderId).map(form -> form.fields().getFirst().key()).orElse(null);
    }

    private int statement(ClassFixture.Contract contract) {
        return folderService.create(contract.contractStateId(), "S1", "S1", null, null, adminId).id();
    }

    private void folder(ClassFixture.Contract contract, String document) {
        folderMetadataService.replace(contract.id(), document, ANY, adminId);
    }

    private List<Integer> foldersFound(String metadata, String range, int principalId) {
        return search.folders(metadata, range, 0, 50, principalId).items().stream().map(hit -> hit.folderId()).toList();
    }

    private MetadataRecords.Page page(int classId, FormTarget target, Asked asked, int principalId) {
        entityManager.flush();
        return records.page(classId, target, asked, 0, 50, principalId);
    }

    private List<Integer> names(int classId, FormTarget target, Asked asked, int principalId) {
        return page(classId, target, asked, principalId).items().stream().map(MetadataRecords.Record::id).toList();
    }

    private FileDetailsDTO upload(int folderId, String metadata) {
        String name = "f" + TestData.nextSequence() + ".txt";
        FileInfoDTO dto = new FileInfoDTO();
        dto.setDescription("d");
        dto.setFolderId(folderId);
        dto.setMetadata(metadata);
        dto.setMultipartFile(new MockMultipartFile("multipartFile", name, "text/plain", name.getBytes(StandardCharsets.UTF_8)));
        FileDetailsDTO made = fileService.createNewFile(dto, adminId, 0);
        entityManager.flush();
        return made;
    }

    private void version(FileDetailsDTO file, int version, String metadata) {
        String name = jdbc.queryForObject("SELECT file_name FROM file_info WHERE id = ?", String.class, file.getFileInfoId());
        FileUploadDTO dto = new FileUploadDTO();
        dto.setFileId(file.getFileInfoId());
        dto.setFileName(name);
        dto.setFileNameWithoutExtension(name);
        dto.setFileDetailsDescription("v" + version);
        dto.setFileDetailsId(file.getId());
        dto.setVersion(version);
        dto.setType("version");
        dto.setMetadata(metadata);
        dto.setMultipartFile(new MockMultipartFile("multipartFile", name + ".txt", "text/plain", ("v" + version).getBytes(StandardCharsets.UTF_8)));
        fileService.createNewFileDetails(dto, adminId);
        entityManager.flush();
    }

    private String metadataOf(int fileDetailsId) {
        return jdbc.queryForObject("SELECT metadata::text FROM file_details WHERE id = ?", String.class, fileDetailsId);
    }

    private int count(String table) {
        entityManager.flush();
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
    }
}

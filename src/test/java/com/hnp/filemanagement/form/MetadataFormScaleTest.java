package com.hnp.filemanagement.form;

import com.hnp.filemanagement.file.domain.MetadataSearchService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderClassAssignment;
import com.hnp.filemanagement.folder.domain.FolderClassService;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.UserFolderGrant;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.ClassFixture;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The searches by range and the records of a class over 20,000 contracts and 100,000 files, measured - for an
 * administrator and for a reader of one folder. Bounded generously: a container, not a benchmark.
 */
@ServiceIntegrationTest
@Tag("scale")
@TestPropertySource(properties = "filemanagement.folder-access.enabled=true")
class MetadataFormScaleTest extends DatabaseSupport {

    private static final int CONTRACTS = 20_000;
    private static final int FILES_EACH = 5;
    private static final long BOUND_MS = 3_000;

    @Autowired
    private MetadataFormSettings settings;
    @Autowired
    private MetadataRecords records;
    @Autowired
    private MetadataSearchService search;
    @Autowired
    private FolderClassService folderClassService;
    @Autowired
    private FolderClassAssignment assignment;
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
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("ranges, a class's records and its defects answer in a moment over 20,000 contracts and 100,000 files")
    void atScale() {
        User admin = TestData.user();
        admin.getRoles().add(roleRepository.save(TestData.role("ADMIN")));
        int adminId = userRepository.save(admin).getId();
        Folder top = FolderFixture.chain(folderRepository, tagGroupRepository, admin).tag();
        int classId = folderClassService.create(ClassFixture.definition("scale" + TestData.nextSequence(), "قرارداد", false, "NONE", null, List.of()), adminId);
        settings.save(classId, FormTarget.FOLDER, FormMode.WARN, List.of(
                new MetadataFormSettings.Row("no", "شماره", "TEXT", true, "C-[0-9]+", "", "", ""),
                new MetadataFormSettings.Row("end_date", "پایان", "DATE", true, "", "", "", "")), adminId);
        settings.save(classId, FormTarget.FILE, FormMode.WARN, List.of(
                new MetadataFormSettings.Row("amount", "مبلغ", "NUMBER", true, "", "0", "", "")), adminId);
        entityManager.flush();
        long started = System.nanoTime();
        jdbc.update("""
                INSERT INTO folder (parent_id, name, display_name, search_name, search_display_name, path, key_path, class_path, class_id,
                                    depth, kind, enabled, state, created_at, created_by, metadata)
                SELECT p.id, 'c' || g, 'قرارداد ' || g, 'C' || g, 'قرارداد' || g, 'pending-' || g, p.key_path || 'c' || g || '/',
                       CASE WHEN p.class_path = '/' THEN '/' || ? || '/' ELSE p.class_path || ? || '/' END, ?, p.depth + 1, 'FOLDER', 1, 0,
                       now(), ?, jsonb_build_object('no', 'C-' || g, 'party', 'شرکت ' || (g % 500), 'end_date', to_char(date '2026-01-01' + g % 2000, 'YYYY-MM-DD'))
                FROM folder p CROSS JOIN generate_series(1, ?) g WHERE p.id = ?""", classId, classId, classId, adminId, CONTRACTS, top.getId());
        jdbc.update("UPDATE folder SET path = ? || id || '/' WHERE class_id = ?", folderRepository.findById(top.getId()).orElseThrow().getPath(), classId);
        jdbc.update("""
                INSERT INTO file_info (external_id, file_name, search_name, code_name, file_name_description, last_version,
                                       folder_id, enabled, state, created_at, created_by)
                SELECT gen_random_uuid()::text, 'm-' || f.id || '-' || g, 'm', 'm', 'm', 1, f.id, 1, 0, now(), ?
                FROM folder f CROSS JOIN generate_series(1, ?) g WHERE f.class_id = ?""", adminId, FILES_EACH, classId);
        jdbc.update("""
                INSERT INTO file_details (file_info_id, external_id, file_name, search_name, file_extension, content_type,
                                          version, version_name, description, search_description, storage_key, file_size,
                                          checksum_sha256, metadata, enabled, state, created_at, created_by)
                SELECT fi.id, gen_random_uuid()::text, fi.file_name || '.txt', fi.file_name, 'txt', 'text/plain', 1, 'v1', '', '',
                       'files/00/' || fi.id || '/rev/v1/x.txt', 1, encode(sha256(convert_to(fi.id::text, 'UTF8')), 'hex'),
                       jsonb_build_object('amount', fi.id % 100000), 1, 0, now(), ?
                FROM file_info fi JOIN folder f ON f.id = fi.folder_id WHERE f.class_id = ?""", adminId, classId);
        System.out.printf("[forms] rows made in %,d ms%n", (System.nanoTime() - started) / 1_000_000);
        for (String table : List.of("folder", "file_info", "file_details", "file_metadata_value", "folder_metadata_value")) {
            jdbc.execute("ANALYZE " + table);
        }
        int one = jdbc.queryForObject("SELECT max(id) FROM folder WHERE class_id = ?", Integer.class, classId);
        entityManager.clear();
        User reader = TestData.user();
        reader.setFolderGrants(new ArrayList<>(List.of(new UserFolderGrant(reader, folderRepository.findById(one).orElseThrow(), FolderPermission.READ))));
        int readerId = userRepository.saveAndFlush(reader).getId();

        String soon = "{\"end_date\":{\"from\":\"2026-03-01\",\"to\":\"2026-03-05\"}}";
        assertThat(timed("contracts ending in five days", () -> search.folders(null, soon, 0, 50, adminId)).items()).hasSize(50);
        assertThat(timed("files of contracts ending in five days", () -> search.files(null, null, null, soon, 0, 50, adminId)).items()).hasSize(50);
        assertThat(timed("files by amount", () -> search.files(null, null, "{\"amount\":{\"from\":5,\"to\":6}}", null, 0, 50, adminId)).items()).isNotEmpty();
        assertThat(timed("files by a wide amount, one folder's reader", () -> search.files(null, null, "{\"amount\":{\"from\":5}}", null, 0, 50, readerId)).items()).hasSize(FILES_EACH);
        for (int who : new int[]{adminId, readerId}) {
            String whose = who == adminId ? "administrator" : "one folder's reader";
            MetadataRecords.Asked all = new MetadataRecords.Asked(null, null, null, false);
            timed("contracts, " + whose, () -> records.page(classId, FormTarget.FOLDER, all, 0, 50, who));
            timed("contracts by part of a name, " + whose, () -> records.page(classId, FormTarget.FOLDER,
                    new MetadataRecords.Asked(null, "{\"party\":\"کت 499\"}", null, false), 0, 50, who));
            assertThat(timed("contracts with a defect - none, " + whose, () -> records.page(classId, FormTarget.FOLDER,
                    MetadataRecords.Asked.DEFECTIVE, 0, 50, who)).items()).isEmpty();
            assertThat(timed("files, " + whose, () -> records.page(classId, FormTarget.FILE, all, 0, 50, who)).items()).isNotEmpty();
            assertThat(timed("files with a defect - none, " + whose, () -> records.page(classId, FormTarget.FILE,
                    MetadataRecords.Asked.DEFECTIVE, 0, 50, who)).items()).isEmpty();
        }
    }

    private <T> T timed(String what, Supplier<T> call) {
        call.get();
        long started = System.nanoTime();
        T result = call.get();
        long ms = (System.nanoTime() - started) / 1_000_000;
        System.out.printf("[forms] %s: %,d ms%n", what, ms);
        assertThat(ms).as(what).isLessThan(BOUND_MS);
        return result;
    }
}

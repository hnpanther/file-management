package com.hnp.filemanagement.access;

import com.hnp.filemanagement.access.domain.AccessShareService;
import com.hnp.filemanagement.access.domain.AccessTarget;
import com.hnp.filemanagement.access.domain.WhoHasAccessService;
import com.hnp.filemanagement.content.ContentSearchService;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.FileTreeService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderContentDTO;
import com.hnp.filemanagement.folder.domain.FolderContentService;
import com.hnp.filemanagement.folder.domain.TreeNodeDTO;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Files given one by one (roadmap 13.25), at a size nobody is expected to reach: 100,000 files with a page of text each in 2,000 folders,
 * and readers with no grant at all who were given 100, 5,000 and 20,000 of them, themselves and through a role. Every list and
 * search that shows such files is timed for each, beside a reader who was given nothing and one who reads all of it. The times
 * are printed, and bounded generously. The rows are the test's transaction's, rolled back.
 */
@ServiceIntegrationTest
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true", "filemanagement.content-search.enabled=true"})
@Tag("scale")
class AccessShareScaleTest extends DatabaseSupport {

    private static final int FOLDERS = 2_000;
    private static final int FILES = 100_000;
    private static final int PEOPLE = 5_000;
    private static final long BOUND_MS = 2_000;

    @Autowired private AccessShareService accessShares;
    @Autowired private WhoHasAccessService whoHasAccess;
    @Autowired private ContentSearchService contentSearch;
    @Autowired private FolderContentService folderContent;
    @Autowired private FileTreeService fileTree;
    @Autowired private FileService fileService;
    @Autowired private FolderRepository folders;
    @Autowired private TagGroupRepository tagGroups;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entityManager;

    private int adminId;
    private int topId;
    private String run;

    @Test
    @DisplayName("100 to 20,000 files given to one reader: the lists, the searches and the pages answer within bounds, and with the right files")
    void atScale() {
        generate();
        List<String> slow = new ArrayList<>();

        User whole = person();
        jdbc.update("INSERT INTO user_folder (user_id, folder_id, permission) VALUES (?, ?, 'READ')", whole.getId(), topId);
        ask("a grant on all of it", whole.getId(), FILES, slow);
        ask("nothing given", person().getId(), 0, slow);
        for (int given : new int[]{100, 5_000, 20_000}) {
            User reader = person();
            jdbc.update("""
                    INSERT INTO access_share (external_id, file_info_id, user_id, created_by, created_at)
                    SELECT gen_random_uuid()::text, id, ?, ?, now() FROM (
                        SELECT id FROM file_info WHERE code_name = ? ORDER BY md5(id::text) LIMIT ?) f""",
                    reader.getId(), adminId, run, given);
            jdbc.execute("ANALYZE access_share");
            ask(given + " given to the person", reader.getId(), given, slow);
        }

        Role role = roles.save(TestData.role("Given" + TestData.nextSequence()));
        User member = person();
        entityManager.flush();
        jdbc.update("INSERT INTO user_role (user_id, role_id) VALUES (?, ?)", member.getId(), role.getId());
        jdbc.update("""
                INSERT INTO access_share (external_id, file_info_id, role_id, created_by, created_at)
                SELECT gen_random_uuid()::text, id, ?, ?, now() FROM (
                    SELECT id FROM file_info WHERE code_name = ? ORDER BY md5(id::text) LIMIT 20000) f""",
                role.getId(), adminId, run);
        // The role is one of many people, as "everybody in finance" is.
        jdbc.update("""
                INSERT INTO app_user (username, personel_code, national_code, first_name, last_name, password, enabled, state, created_at)
                SELECT 'scale-' || ? || '-' || g, 500000000 + g, 's' || g, 'a', 'b', 'x', 1, 0, now()
                FROM generate_series(1, ?) g""", run, PEOPLE);
        jdbc.update("INSERT INTO user_role (user_id, role_id) SELECT id, ? FROM app_user WHERE username LIKE 'scale-' || ? || '-%'",
                role.getId(), run);
        for (String table : List.of("access_share", "user_role", "app_user")) {
            jdbc.execute("ANALYZE " + table);
        }
        ask("20000 given to a role of 5,001 people", member.getId(), 20_000, slow);

        int file = jdbc.queryForObject("SELECT min(file_info_id) FROM access_share WHERE role_id = ?", Integer.class, role.getId());
        var answer = timed("who has access to a file, a role of 5,001", slow, () -> whoHasAccess.of(AccessTarget.file(file), true, adminId));
        assertThat(answer.shares()).anySatisfy(given -> assertThat(given.people()).isEqualTo(PEOPLE + 1));
        assertThat(slow).as("slower than " + BOUND_MS + " ms").isEmpty();
    }

    /** Every place that shows the files given to {@code readerId}, timed; {@code given} is how many of them there must be. */
    private void ask(String who, int readerId, int given, List<String> slow) {
        entityManager.clear();
        var list = timed(who + ": the file list", slow, () -> fileService.getPageFileInfo(20, 0, "", readerId));
        assertThat(list.getContent()).hasSize(Math.min(20, given));
        timed(who + ": the file list, searched", slow, () -> fileService.getPageFileInfo(20, 0, "g-77", readerId));
        timed(who + ": the explorer's search", slow, () -> folderContent.search("g-77", null, 0, 25, readerId));
        if (given == 0) {
            assertThatThrownBy(() -> folderContent.contentOf(topId, 0, 100, readerId)).isInstanceOf(AccessDeniedException.class);
        } else {
            FolderContentDTO top = timed(who + ": the explorer, 2,000 folders", slow, () -> folderContent.contentOf(topId, 0, 100, readerId));
            timed(who + ": the tree, 2,000 folders", slow,
                    () -> fileTree.getLevel(TreeNodeDTO.NodeType.FOLDER, topId, "", 0, 100, readerId));
            int folder = top.folders().getFirst().id();
            var inside = timed(who + ": one folder of it", slow, () -> folderContent.contentOf(folder, 0, 100, readerId));
            assertThat(inside.files()).isNotEmpty();
        }
        var common = timed(who + ": a word on every page", slow, () -> contentSearch.search(run + " شرکت", false, 0, 20, readerId));
        assertThat(common.items()).hasSize(Math.min(20, given));
        timed(who + ": a word on 1% of the pages", slow, () -> contentSearch.search(run + " صدپپ", false, 0, 20, readerId));
        timed(who + ": a rare word", slow, () -> contentSearch.search(run + " نادرپپپپ", false, 0, 20, readerId));
        var received = timed(who + ": shared with me", slow, () -> accessShares.receivedBy(readerId, 0, 50));
        assertThat(received.items()).hasSize(given == FILES ? 0 : Math.min(50, given));
    }

    private void generate() {
        User admin = TestData.user();
        admin.getRoles().add(roles.save(TestData.role("ADMIN")));
        admin = users.save(admin);
        adminId = admin.getId();
        Folder top = FolderFixture.chain(folders, tagGroups, admin).subCategory();
        entityManager.flush();
        topId = top.getId();
        run = "مقیاس" + Long.toString(TestData.nextSequence() + 1000, 36).replaceAll("[0-9]", "");
        long started = System.nanoTime();
        jdbc.update("""
                INSERT INTO folder (id, parent_id, name, display_name, search_name, search_display_name, path, key_path, depth, kind, enabled, state, created_at)
                SELECT n.id, p.id, n.name, n.name, n.name, n.name, p.path || n.id || '/', p.key_path || n.name || '/', p.depth + 1, 'FOLDER', 1, 0, now()
                FROM folder p, (SELECT nextval(pg_get_serial_sequence('folder', 'id')) AS id, 'S-' || lpad(g::text, 5, '0') AS name
                                FROM generate_series(1, ?) g) n
                WHERE p.id = ?""", FOLDERS, topId);
        jdbc.update("""
                INSERT INTO file_info (external_id, file_name, search_name, code_name, file_name_description, last_version,
                                       folder_id, enabled, state, created_at, created_by)
                SELECT gen_random_uuid()::text, 'g-' || g, 'G-' || g, ?, 'c', 1, f.ids[1 + g % ?], 1, 0, now(), ?
                FROM generate_series(1, ?) g,
                     (SELECT array_agg(id ORDER BY id) AS ids FROM folder WHERE parent_id = ? AND name LIKE 'S-%') f""",
                run, FOLDERS, adminId, FILES, topId);
        jdbc.update("""
                INSERT INTO file_details (file_info_id, external_id, file_name, search_name, file_extension, content_type,
                                          version, version_name, description, search_description, storage_key, file_size,
                                          enabled, state, created_at, created_by)
                SELECT fi.id, gen_random_uuid()::text, fi.file_name || '.pdf', fi.search_name, 'pdf', 'application/pdf', 1, 'v1',
                       '', '', 'files/00/' || fi.id || '/rev/v1/x.pdf', 1, 1, 0, now(), ?
                FROM file_info fi WHERE fi.code_name = ?""", adminId, run);
        jdbc.update("""
                INSERT INTO file_content (file_details_id, state, lane, next_attempt_at, queued_at, read_at)
                SELECT d.id, 'DONE', 'OCR', now(), now(), now()
                FROM file_details d JOIN file_info fi ON fi.id = d.file_info_id WHERE fi.code_name = ?""", run);
        jdbc.update("""
                INSERT INTO file_content_page (file_details_id, page_number, part, unit, source, text, search_text)
                SELECT d.id, 1, 0, 'PAGE', 'OCR', t.text, t.text
                FROM file_details d JOIN file_info fi ON fi.id = d.file_info_id
                CROSS JOIN LATERAL (
                    SELECT ? || ' شرکت صد' || translate((d.id % 100)::text, '0123456789', 'ابپتثجچحخد')
                           || ' نادر' || translate((d.id % 10000)::text, '0123456789', 'ابپتثجچحخد') || ' '
                           || (SELECT string_agg('و' || translate((floor(random() * 5000))::int::text, '0123456789', 'ابپتثجچحخد'), ' ')
                               FROM generate_series(1, 40) w WHERE w > 0 * d.id) AS text) t
                WHERE fi.code_name = ?""", run, run);
        for (String table : List.of("folder", "file_info", "file_details", "file_content", "file_content_page")) {
            jdbc.execute("ANALYZE " + table);
        }
        System.out.printf("[13.25] %,d files of a page in %,d folders written in %,d ms%n", FILES, FOLDERS,
                (System.nanoTime() - started) / 1_000_000);
    }

    private User person() {
        User person = users.save(TestData.user());
        entityManager.flush();
        return person;
    }

    private static <T> T timed(String what, List<String> slow, Supplier<T> call) {
        call.get();
        long started = System.nanoTime();
        T result = call.get();
        long ms = (System.nanoTime() - started) / 1_000_000;
        System.out.printf("[13.25] %s: %,d ms%n", what, ms);
        if (ms >= BOUND_MS) {
            slow.add(what + ": " + ms + " ms");
        }
        return result;
    }
}

package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Retention over 20,000 folders and 200,000 files (roadmap 13.5): the disposal list's page, and what every delete and
 * every move now asks first. Run with {@code -Pscale}.
 */
@Tag("scale")
@ServiceIntegrationTest
@TestPropertySource(properties = "filemanagement.folder-access.enabled=true")
class RetentionScaleTest extends DatabaseSupport {

    static final int FOLDERS = 20_000;
    static final int FILES_EACH = 10;
    static final long PAGE_BOUND_MS = 3_000;
    static final long ONE_BOUND_MS = 300;

    @Autowired
    private RetentionRules rules;
    @Autowired
    private LegalHolds holds;
    @Autowired
    private RetentionProtection protection;
    @Autowired
    private DisposalList disposal;
    @Autowired
    private FolderService folderService;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private EntityManager entityManager;

    private int adminId;

    @Test
    @DisplayName("200,000 files: the disposal list's first and a deep page, one file, one folder and the whole tree asked - each in its time")
    void atScale() {
        User admin = TestData.user();
        admin.getRoles().add(roleRepository.save(TestData.role("ADMIN")));
        adminId = userRepository.save(admin).getId();
        int rootId = folderRepository.findFirstByKind(FolderKind.ROOT).orElseThrow().getId();
        int n = TestData.nextSequence();
        int big = folderService.create(rootId, "KEEP" + n, "KEEP" + n, null, "keep" + n, adminId).id();
        entityManager.flush();
        generate(folderRepository.findById(big).orElseThrow());
        int one = jdbc.queryForObject("SELECT min(id) FROM folder WHERE parent_id = ?", Integer.class, big);
        int file = jdbc.queryForObject("SELECT max(id) FROM file_info WHERE folder_id = ?", Integer.class, one);
        String bigPath = folderRepository.findById(big).orElseThrow().getPath();
        String onePath = folderRepository.findById(one).orElseThrow().getPath();

        measure("a file asked, no rule and no hold", ONE_BOUND_MS, () -> protection.ofFile(file));
        rules.create(new RetentionRules.Draft("all", big, null, 60, RetentionRules.Unit.MONTHS, null), adminId);
        rules.create(new RetentionRules.Draft("one", one, null, 24, RetentionRules.Unit.MONTHS, null), adminId);
        int hold = holds.place("h", "r", adminId);
        holds.holdFile(hold, file, adminId);

        var first = measure("the disposal list, page 1", PAGE_BOUND_MS, () -> disposal.page(adminId, 0, 50));
        assertThat(first.items()).hasSize(50);
        assertThat(first.more()).isTrue();
        var deep = measure("the disposal list, page 1,000", PAGE_BOUND_MS, () -> disposal.page(adminId, 999, 50));
        assertThat(deep.items()).hasSize(50);

        assertThat(measure("a file asked", ONE_BOUND_MS, () -> protection.ofFile(file)).onHold()).isTrue();
        assertThat(measure("a folder of ten files asked", ONE_BOUND_MS, () -> protection.ofTree(onePath)).onHold()).isTrue();
        var tree = measure("the tree of 200,000 files asked", PAGE_BOUND_MS, () -> protection.ofTree(bigPath));
        assertThat(tree.kept()).isEqualTo(FOLDERS * FILES_EACH / 2);
    }

    /** Ten files a folder, stored one to ten years ago: under a rule of five years, half of them are due. */
    private void generate(Folder parent) {
        long started = System.nanoTime();
        jdbc.update("""
                INSERT INTO folder (id, parent_id, name, search_name, display_name, search_display_name, path, key_path, depth,
                                    class_path, kind, enabled, state, created_at)
                SELECT n.id, ?, 'K-' || n.g, 'K-' || n.g, 'K-' || n.g, 'K-' || n.g, ? || n.id || '/', ? || 'K-' || n.g || '/', ?,
                       '/', 'FOLDER', 1, 0, now()
                FROM (SELECT nextval(pg_get_serial_sequence('folder', 'id')) AS id, g FROM generate_series(1, ?) g) n
                """, parent.getId(), parent.getPath(), parent.getKeyPath(), parent.getDepth() + 1, FOLDERS);
        jdbc.update("""
                INSERT INTO file_info (external_id, file_name, search_name, code_name, file_name_description, last_version,
                                       folder_id, enabled, state, created_at, created_by)
                SELECT gen_random_uuid()::text, 'keep-' || f.id || '-' || y, 'KEEP-' || f.id || '-' || y, 'c', 'c', 1, f.id, 1, 0,
                       now() - make_interval(years => y) + interval '1 day', ?
                FROM folder f CROSS JOIN generate_series(1, ?) y WHERE f.parent_id = ?
                """, adminId, FILES_EACH, parent.getId());
        jdbc.update("""
                INSERT INTO file_details (file_info_id, external_id, file_name, search_name, file_extension, content_type,
                                          version, version_name, description, search_description, storage_key, file_size,
                                          enabled, state, created_at, created_by)
                SELECT i.id, gen_random_uuid()::text, i.file_name || '.txt', i.search_name, 'txt', 'text/plain', 1, 'v1',
                       '', '', 'keep/' || i.id, 10, 1, 0, i.created_at, ?
                FROM file_info i JOIN folder f ON f.id = i.folder_id WHERE f.parent_id = ?
                """, adminId, parent.getId());
        jdbc.execute("ANALYZE folder, file_info, file_details");
        System.out.printf("[13.5] generated %,d files in %,d ms%n", FOLDERS * FILES_EACH, (System.nanoTime() - started) / 1_000_000);
    }

    private <T> T measure(String what, long bound, Supplier<T> call) {
        entityManager.flush();
        entityManager.clear();
        long started = System.nanoTime();
        T answer = call.get();
        long ms = (System.nanoTime() - started) / 1_000_000;
        System.out.printf("[13.5] %-48s time=%6d ms%n", what, ms);
        assertThat(ms).as(what + ": milliseconds").isLessThan(bound);
        return answer;
    }
}

package com.hnp.filemanagement.archive;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.storage.BlobStore;
import com.hnp.filemanagement.storage.StorageKey;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The largest ZIP the shipped bounds allow - {@value #FILES} files, just under 2 GB - out of a bucket of
 * {@value #OTHERS} other files: what settling it takes, that it is sent as it is read and not gathered first, and that a
 * bucket far above the bounds is refused at the cost of the bound and not of the bucket.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "spring.jpa.open-in-view=false")
@Tag("scale")
class FolderArchiveScaleTest extends DatabaseSupport {

    static final int FILES = 5_000;
    static final int COMPANIES = 20_000;
    static final int OTHERS = 300_000;
    /** 5,000 of these are 1.95 GB. */
    static final int BYTES = 418_000;

    @LocalServerPort private int port;
    @Autowired private ApiKeyService apiKeys;
    @Autowired private UserRepository users;
    @Autowired private FolderRepository folders;
    @Autowired private TagGroupRepository tagGroups;
    @Autowired private BlobStore blobStore;
    @Autowired private JdbcTemplate jdbc;

    private final HttpClient http = HttpClient.newHttpClient();
    private int ownerId;
    private Folder bucket;
    private int company;
    private StorageKey blob;

    @BeforeEach
    void setUp() {
        User owner = users.save(TestData.user());
        ownerId = owner.getId();
        int n = TestData.nextSequence();
        bucket = FolderFixture.category(folders, owner, "Archive" + n, tagGroups.save(TestData.tagGroup(owner, "ar" + n)));
        blob = StorageKey.of("files/zz/archive-scale-" + n + "/x.pdf");
        byte[] bytes = new byte[BYTES];
        new Random(1).nextBytes(bytes);
        blobStore.put(blob, new ByteArrayInputStream(bytes));
        generate();
        company = jdbc.queryForObject("SELECT id FROM folder WHERE parent_id = ? AND name = 'C-010000'", Integer.class, bucket.getId());
    }

    @AfterEach
    void removeTheBucket() {
        String below = bucket.getPath() + "%";
        jdbc.update("DELETE FROM file_details d USING file_info fi, folder fo WHERE d.file_info_id = fi.id AND fi.folder_id = fo.id AND fo.path LIKE ?", below);
        jdbc.update("DELETE FROM file_info fi USING folder fo WHERE fi.folder_id = fo.id AND fo.path LIKE ?", below);
        jdbc.update("DELETE FROM folder WHERE path LIKE ? AND id <> ?", below, bucket.getId());
        blobStore.delete(blob);
    }

    @Test
    @DisplayName("five thousand files, 1.95 GB, out of three hundred thousand: begun in seconds, sent without being gathered; the bucket refused as fast")
    void theLargestOne() throws Exception {
        String wide = key(bucket.getId());
        String narrow = key(company);
        for (String credential : List.of(narrow, wide)) {
            // Once untimed: the first request pays for the JIT and the statement's plan.
            head(company, credential);
            long started = System.nanoTime();
            HttpResponse<Void> settled = head(company, credential);
            long ms = (System.nanoTime() - started) / 1_000_000;
            System.out.printf("[archive] settled %,d files in %,d ms (%s key)%n", FILES, ms, credential.equals(wide) ? "bucket" : "folder");
            assertThat(settled.statusCode()).isEqualTo(200);
            assertThat(settled.headers().firstValue("X-Archive-Files")).hasValue(String.valueOf(FILES));
            assertThat(ms).isLessThan(3_000);
        }
        long started = System.nanoTime();
        assertThat(head(bucket.getId(), wide).statusCode()).isEqualTo(400);
        long refusedMs = (System.nanoTime() - started) / 1_000_000;
        System.out.printf("[archive] the bucket of %,d files refused in %,d ms%n", OTHERS + FILES, refusedMs);
        assertThat(refusedMs).isLessThan(3_000);

        System.gc();
        long before = heap();
        AtomicLong peak = new AtomicLong();
        AtomicBoolean done = new AtomicBoolean();
        Thread watch = Thread.ofPlatform().daemon().start(() -> {
            while (!done.get()) {
                System.gc();
                peak.accumulateAndGet(heap(), Math::max);
                try {
                    Thread.sleep(2_000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        started = System.nanoTime();
        HttpResponse<InputStream> answer = http.send(request(company, narrow).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        long firstByteMs = (System.nanoTime() - started) / 1_000_000;
        int files = 0;
        long bytes = 0;
        byte[] buffer = new byte[256 * 1024];
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(answer.body(), 256 * 1024))) {
            while (zip.getNextEntry() != null) {
                files++;
                for (int read = zip.read(buffer); read >= 0; read = zip.read(buffer)) {
                    bytes += read;
                }
            }
        }
        done.set(true);
        watch.join();
        double seconds = (System.nanoTime() - started) / 1e9;
        System.out.printf("[archive] %,d files, %,d MB in %.1f s (%.0f MB/s), first byte after %,d ms, live heap +%d MB%n", files,
                bytes >> 20, seconds, (bytes >> 20) / seconds, firstByteMs, (peak.get() - before) >> 20);
        assertThat(files).isEqualTo(FILES);
        assertThat(bytes).isEqualTo((long) FILES * BYTES);
        assertThat(peak.get() - before).as("what is live while 2 GB go through").isLessThan(200L << 20);
    }

    private static long heap() {
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private HttpResponse<Void> head(int folderId, String credential) throws Exception {
        return http.send(request(folderId, credential).HEAD().build(), HttpResponse.BodyHandlers.discarding());
    }

    private HttpRequest.Builder request(int folderId, String credential) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/folders/" + folderId + "/archive"))
                .header("Authorization", "Bearer " + credential);
    }

    private String key(int folderId) {
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("scale " + TestData.nextSequence());
        request.setFolderGrants(List.of(folderId + ":READ"));
        return apiKeys.create(request, ownerId).credential();
    }

    /** The companies, one of them holding the files exported in fifty folders of its own and the rest fifteen each; two revisions a file. */
    private void generate() {
        String folder = """
                INSERT INTO folder (id, parent_id, name, search_name, display_name, search_display_name, path, key_path,
                                    depth, kind, enabled, state, created_at)
                SELECT n.id, p.id, n.name, n.name, n.name, n.name, p.path || n.id || '/', p.key_path || n.name || '/', p.depth + 1,
                       'FOLDER', 1, 0, now()
                FROM folder p, LATERAL (SELECT nextval(pg_get_serial_sequence('folder', 'id')) AS id, ? || lpad(g::text, 6, '0') AS name
                                        FROM generate_series(1, ?) g WHERE p.id IS NOT NULL) n
                WHERE %s
                """;
        jdbc.update(folder.formatted("p.id = ?"), "C-", COMPANIES, bucket.getId());
        jdbc.update(folder.formatted("p.parent_id = ? AND p.name = 'C-010000'"), "M-", 50, bucket.getId());
        String files = """
                INSERT INTO file_info (external_id, file_name, search_name, code_name, file_name_description, last_version,
                                       folder_id, enabled, state, created_at, created_by)
                SELECT gen_random_uuid()::text, 'doc-' || s, 'doc-' || s, 'doc', 'doc', 2, f.id, 1, 0, now(), ?
                FROM folder f, generate_series(1, ?) s
                WHERE f.path LIKE ? || '%' AND f.depth = ? AND f.name <> 'C-010000'
                """;
        jdbc.update(files, ownerId, OTHERS / COMPANIES, bucket.getPath(), bucket.getDepth() + 1);
        jdbc.update(files, ownerId, FILES / 50, bucket.getPath(), bucket.getDepth() + 2);
        jdbc.update("""
                INSERT INTO file_details (file_info_id, external_id, file_name, search_name, file_extension, content_type,
                                          version, version_name, description, search_description, storage_key, file_size,
                                          enabled, state, created_at, created_by)
                SELECT fi.id, gen_random_uuid()::text, fi.file_name, fi.file_name, 'pdf', 'application/pdf', v, 'v' || v,
                       '', '', ?, ?, 1, 0, now(), ?
                FROM file_info fi JOIN folder fo ON fo.id = fi.folder_id, generate_series(1, 2) v
                WHERE fo.path LIKE ? || '%'
                """, blob.value(), BYTES, ownerId, bucket.getPath());
        for (String table : List.of("folder", "file_info", "file_details")) {
            jdbc.execute("ANALYZE " + table);
        }
    }
}

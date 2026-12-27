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
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A folder's ZIP over a real connection: what only the wire shows - that one which fails half way is never taken for a
 * whole one, that a slow receiver holds no database connection, and how many one receiver may have at once.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        // As the application is shipped: with it on, which is Spring Boot's default, every request holds its connection to the end.
        properties = "spring.jpa.open-in-view=false")
class FolderArchiveTransferTest extends DatabaseSupport {

    /** Far more than the buffers between the server and a client that does not read. */
    private static final int BYTES = 12 * 1024 * 1024;

    @LocalServerPort private int port;
    @Autowired private ApiKeyService apiKeys;
    @Autowired private UserRepository users;
    @Autowired private FolderRepository folders;
    @Autowired private TagGroupRepository tagGroups;
    @Autowired private BlobStore blobStore;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private HikariDataSource pool;

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<String> stored = new ArrayList<>();
    private int ownerId;
    private Folder folder;
    private String credential;

    @BeforeEach
    void setUp() {
        User owner = users.save(TestData.user());
        ownerId = owner.getId();
        int n = TestData.nextSequence();
        folder = FolderFixture.category(folders, owner, "Transfer" + n, tagGroups.save(TestData.tagGroup(owner, "tr" + n)));
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("transfer " + n);
        request.setFolderGrants(List.of(folder.getId() + ":READ"));
        credential = apiKeys.create(request, ownerId).credential();
    }

    /** The database and the store are shared by every test class: a revision left without its bytes is another's failure. */
    @AfterEach
    void removeTheFiles() {
        jdbc.update("DELETE FROM file_details d USING file_info fi WHERE d.file_info_id = fi.id AND fi.folder_id = ?", folder.getId());
        jdbc.update("DELETE FROM file_info WHERE folder_id = ?", folder.getId());
        // Whatever a test left unread is let go first: a file still being sent cannot be removed on Windows.
        http.shutdownNow();
        stored.stream().map(StorageKey::of).filter(blobStore::exists).forEach(FolderArchiveTransferTest.this::remove);
    }

    @Test
    @DisplayName("a file whose bytes are gone half way through: the transfer breaks, and what arrived is not a ZIP")
    void aFailureHalfWayIsSeen() throws Exception {
        file("a", BYTES);
        String gone = file("b", 1000);
        blobStore.delete(StorageKey.of(gone));

        HttpResponse<InputStream> answer = ask();
        assertThat(answer.statusCode()).isEqualTo(200);
        ByteArrayOutputStream arrived = new ByteArrayOutputStream();
        assertThatThrownBy(() -> answer.body().transferTo(arrived)).as("never an ordinary end").isInstanceOf(IOException.class);
        assertThat(arrived.size()).as("some of it had come").isGreaterThan(1024 * 1024);
        Path half = Files.createTempFile("half", ".zip");
        try {
            Files.write(half, arrived.toByteArray());
            assertThatThrownBy(() -> new ZipFile(half.toFile()).close()).isInstanceOf(IOException.class);
        } finally {
            Files.delete(half);
        }
    }

    @Test
    @DisplayName("a failure before the first byte is an ordinary answer: a status and a reason, no ZIP")
    void aFailureBeforeTheFirstByte() throws Exception {
        blobStore.delete(StorageKey.of(file("a", 1000)));
        HttpResponse<InputStream> answer = ask();
        assertThat(answer.statusCode()).isEqualTo(404);
        assertThat(answer.headers().firstValue("Content-Type")).hasValueSatisfying(type -> assertThat(type).contains("json"));
        assertThat(answer.headers().firstValue("Content-Disposition")).isEmpty();
    }

    @Test
    @DisplayName("two receivers that do not read: no database connection held, a third refused with 429 - and served once they are gone")
    void slowReceivers() throws Exception {
        file("a", BYTES);
        HttpResponse<InputStream> first = ask();
        HttpResponse<InputStream> second = ask();
        assertThat(List.of(first.statusCode(), second.statusCode())).containsOnly(200);

        eventually(() -> pool.getHikariPoolMXBean().getActiveConnections() == 0, "no connection in use while the ZIPs are being received");
        HttpResponse<InputStream> third = ask();
        assertThat(third.statusCode()).isEqualTo(429);
        assertThat(third.headers().firstValue("Retry-After")).isPresent();
        assertThat(new String(third.body().readAllBytes())).contains("2 folder exports already");

        assertThat(first.body().readAllBytes().length).as("whole, once it is read").isGreaterThan(BYTES);
        second.body().close();
        eventually(() -> {
            try (InputStream body = ask().body()) {
                return new String(body.readNBytes(2)).equals("PK");
            }
        }, "both places are free again");
    }

    // ---------------------------------------------------------------- helpers

    private void remove(StorageKey key) {
        try {
            eventually(() -> {
                try {
                    blobStore.delete(key);
                    return true;
                } catch (RuntimeException stillOpen) {
                    return !blobStore.exists(key);
                }
            }, "removed " + key);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private interface Condition {
        boolean holds() throws Exception;
    }

    private static void eventually(Condition condition, String what) throws Exception {
        long until = System.nanoTime() + 20_000_000_000L;
        while (!condition.holds()) {
            assertThat(System.nanoTime()).as(what).isLessThan(until);
            Thread.sleep(50);
        }
    }

    private HttpResponse<InputStream> ask() throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/folders/" + folder.getId() + "/archive"))
                .header("Authorization", "Bearer " + credential).build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    /** A file of bytes that do not compress, stored under a key of the test's own. */
    private String file(String title, int size) {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        String key = "files/zz/archive-" + folder.getId() + "/" + title + ".pdf";
        blobStore.put(StorageKey.of(key), new ByteArrayInputStream(bytes));
        stored.add(key);
        Integer id = jdbc.queryForObject("""
                INSERT INTO file_info (external_id, file_name, search_name, code_name, file_name_description, last_version,
                                       folder_id, enabled, state, created_at, created_by)
                VALUES (gen_random_uuid()::text, ?, ?, 'x', 'x', 1, ?, 1, 0, now(), ?) RETURNING id
                """, Integer.class, title, title, folder.getId(), ownerId);
        jdbc.update("""
                INSERT INTO file_details (file_info_id, external_id, file_name, search_name, file_extension, content_type, version,
                                          version_name, description, search_description, storage_key, file_size, enabled, state,
                                          created_at, created_by)
                VALUES (?, gen_random_uuid()::text, ?, ?, 'pdf', 'application/pdf', 1, 'v1', '', '', ?, ?, 1, 0, now(), ?)
                """, id, title, title, key, size, ownerId);
        return key;
    }
}

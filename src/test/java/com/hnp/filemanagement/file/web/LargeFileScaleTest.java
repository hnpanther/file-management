package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.s3api.S3Controller;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.storage.S3BlobStore;
import com.hnp.filemanagement.storage.StorageKey;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.StorageRootSupport;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.support.TestDatabases;
import com.hnp.filemanagement.support.TestObjectStores;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Files over 2 and 4 GiB by every way in, and back (roadmap 13.21): none has to fit in memory - the heap is smaller
 * than any of them - what is stored is what was sent, and no database connection is held while a file arrives.
 *
 * <p>It writes up to about 20 GB at a time and takes minutes; {@code -Dlarge-file.temp=} and {@code -Dlarge-file.storage=}
 * put the two directories on another disk.
 */
@Tag("scale")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@TestPropertySource(properties = {
        "filemanagement.base-dir=${large-file.storage:./target/large-file-storage/}",
        "spring.servlet.multipart.location=${large-file.temp:./target/large-file-temp}",
        "spring.servlet.multipart.max-file-size=6GB",
        "spring.servlet.multipart.max-request-size=6GB",
        "server.tomcat.max-swallow-size=6GB",
        // As the application runs; the tests' own properties leave Spring's default.
        "spring.jpa.open-in-view=false",
        "filemanagement.webdav.enabled=true"})
class LargeFileScaleTest extends StorageRootSupport {

    private static final long MIB = 1024L * 1024;
    private static final long GIB = 1024 * MIB;
    private static final Pattern CSRF = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"");
    private static final String PASSWORD = "Large-File-Test-1";
    private static final String BOUNDARY = "the-boundary";

    // A database of its own: it commits an administrator and a policy for files nobody else has.
    private static final PostgreSQLContainer<?> DATABASE = TestDatabases.startPrivatePostgres();

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @AfterAll
    static void stopDatabase() {
        DATABASE.stop();
    }

    @LocalServerPort
    private int port;
    @Autowired
    private UploadTempDirectory uploadTempDirectory;
    @Autowired
    private ApiKeyService apiKeyService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private AppSettingService settings;
    @Autowired
    private OrgUnitService units;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private HikariDataSource connections;
    @Autowired
    private JdbcTemplate jdbc;

    private User owner;
    private Folder folder;
    private HttpClient client;

    @BeforeEach
    void setUp() {
        assertThat(Runtime.getRuntime().maxMemory()).as("no file here fits in the heap: run with less").isLessThan(2 * GIB);
        owner = TestData.user();
        owner.setPassword(passwordEncoder.encode(PASSWORD));
        owner.getRoles().add(roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> roleRepository.save(TestData.role(FixedRole.ADMIN.roleName()))));
        owner = userRepository.save(owner);
        assertThat(jdbc.update("UPDATE upload_policy_rule SET max_size_bytes = ? WHERE extension = 'txt'", 6 * GIB)).isPositive();
        long n = TestData.nextSequence();
        folder = FolderFixture.category(folderRepository, owner, "Large" + n, tagGroupRepository.save(TestData.tagGroup(owner, "lg" + n)));
        client = HttpClient.newBuilder().cookieHandler(new CookieManager()).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Test
    @DisplayName("the IMS: a document of 5 GiB is registered from its form and downloaded again, whole and from past 4 GiB")
    void theIms() throws Exception {
        settings.createAndSelectDocControlRootFolder("ImsLarge" + TestData.nextSequence(), owner.getId());
        int unit = units.create("LRG" + TestData.nextSequence(), "Large", null, owner.getId()).id();
        signIn();
        Sent sent = new Sent(5 * GIB + 1);
        String code = "WI-LARGE-" + TestData.nextSequence();
        long began = System.nanoTime();
        HttpResponse<String> answer = client.send(request("/document-control/documents/legacy")
                .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(form(Map.of("documentType", "WI", "existingCode", code, "title", "Large", "ownerUnitId", "" + unit,
                        "_csrf", token("/document-control/documents")), "documentFile", "large.txt", sent)).build(), BodyHandlers.ofString());
        report("IMS upload", sent.size, began);
        assertThat(answer.statusCode()).isEqualTo(302);
        String document = answer.headers().firstValue("Location").orElseThrow();
        assertThat(document).as("registered, not sent back to the list with an error").matches(".*/document-control/documents/[0-9a-f-]{36}");
        assertStored(code, sent);

        String revision = jdbc.queryForObject("SELECT r.external_id FROM controlled_document_revision r JOIN controlled_document d"
                + " ON d.id = r.document_id WHERE d.code = ?", String.class, code);
        String download = URI.create(document).getPath() + "/revisions/" + revision + "/download";
        began = System.nanoTime();
        assertDownloads(request(download), sent);
        report("IMS download", sent.size, began);
    }

    @Test
    @DisplayName("v1, v2 and the drive at once, each over 2 GiB; then a new version of 4 GiB of one of them")
    void theOthersTogether() throws Exception {
        String key = "Bearer " + key(ApiKeyKind.V1).credential();
        String basic = "Basic " + Base64.getEncoder().encodeToString((owner.getUsername() + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        Sent v1 = new Sent(2 * GIB + 1);
        Sent v2 = new Sent(2 * GIB + 2);
        Sent drive = new Sent(2 * GIB + 3);
        long began = System.nanoTime();
        try (ExecutorService together = Executors.newFixedThreadPool(3)) {
            List<Future<Integer>> answers = together.invokeAll(List.<Callable<Integer>>of(
                    () -> status(request("/api/v1/files").header("Authorization", key).header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                            .POST(form(Map.of("description", "x", "folderId", "" + folder.getId()), "multipartFile", "one.txt", v1))),
                    () -> status(request("/api/v2/" + folder.getName() + "/two/two.txt").header("Authorization", key)
                            .header("Content-Type", "text/plain").PUT(v2.publisher())),
                    () -> status(request("/dav/" + folder.getName() + "/drive.txt").header("Authorization", basic).PUT(drive.publisher()))));
            assertThat(answers.get(0).get()).isEqualTo(200);
            assertThat(answers.get(1).get()).isEqualTo(201);
            assertThat(answers.get(2).get()).isEqualTo(201);
        }
        report("v1, v2 and the drive together", v1.size + v2.size + drive.size, began);
        assertStored("one", v1);
        assertStored("two", v2);
        assertStored("drive", drive);
        assertDownloads(request("/dav/" + folder.getName() + "/drive.txt").header("Authorization", basic), drive);

        Sent next = new Sent(4 * GIB + 1);
        began = System.nanoTime();
        assertThat(status(request("/api/v2/" + folder.getName() + "/two/two.txt").header("Authorization", key)
                .header("Content-Type", "text/plain").PUT(next.publisher()))).isEqualTo(201);
        report("v2, a new version", next.size, began);
        assertStored("two", next);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM file_details WHERE file_name LIKE 'two%'", Integer.class)).isEqualTo(2);
    }

    @Test
    @DisplayName("S3: an object of 5 GiB in parts")
    void s3() throws Exception {
        ApiKeyCreatedDTO key = key(ApiKeyKind.S3);
        String bucket = folder.getName().toLowerCase(Locale.ROOT);
        long part = 512 * MIB;
        Sent sent = new Sent(5 * GIB + 1);
        long began = System.nanoTime();
        try (S3Client s3 = S3Client.builder().endpointOverride(URI.create("http://localhost:" + port + S3Controller.MOUNT))
                .region(Region.US_EAST_1).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(key.keyId(), key.credential())))
                .build()) {
            String upload = s3.createMultipartUpload(r -> r.bucket(bucket).key("parts.txt")).uploadId();
            List<CompletedPart> parts = new ArrayList<>();
            for (long from = 0; from < sent.size; from += part) {
                int number = parts.size() + 1;
                long start = from;
                long length = Math.min(part, sent.size - from);
                String tag = s3.uploadPart(r -> r.bucket(bucket).key("parts.txt").uploadId(upload).partNumber(number),
                        RequestBody.fromContentProvider(() -> new Pattern8(start, start + length), length, "text/plain")).eTag();
                parts.add(CompletedPart.builder().partNumber(number).eTag(tag).build());
            }
            s3.completeMultipartUpload(r -> r.bucket(bucket).key("parts.txt").uploadId(upload).multipartUpload(m -> m.parts(parts)));
            report("S3 upload in parts", sent.size, began);
            sent.hash = hashOf(new Pattern8(0, sent.size));
            assertStored("parts", sent);
            assertThat(s3.headObject(r -> r.bucket(bucket).key("parts.txt")).contentLength()).isEqualTo(sent.size);
        }
    }

    @Test
    @DisplayName("the object store: a file over 2 GiB is written in parts and read back")
    void theObjectStore() throws Exception {
        String prefix = "large-file";
        long size = 2 * GIB + 1;
        try (S3Client s3 = TestObjectStores.client()) {
            S3BlobStore store = new S3BlobStore(s3, TestObjectStores.BUCKET, prefix, (int) (16 * MIB));
            StorageKey key = StorageKey.of("files/s000/1/rev/v1/large.txt");
            long began = System.nanoTime();
            var stored = store.put(key, new Pattern8(0, size));
            report("object store, write", size, began);
            assertThat(stored.sizeBytes()).isEqualTo(size);
            assertThat(store.open(key).contentLength()).isEqualTo(size);
            try (InputStream in = store.open(key).getInputStream()) {
                assertThat(hashOf(in)).isEqualTo(stored.checksumSha256());
            }
        } finally {
            TestObjectStores.clear(prefix);
        }
    }

    // ---------------------------------------------------------------- what is asserted of each

    private void assertStored(String name, Sent sent) throws IOException {
        Map<String, Object> row = jdbc.queryForMap("SELECT file_size, checksum_sha256 FROM file_details WHERE file_name LIKE ?"
                + " ORDER BY id DESC LIMIT 1", name + "%");
        assertThat(row.get("file_size")).isEqualTo(sent.size);
        assertThat(row.get("checksum_sha256")).as("the bytes sent are the bytes stored").isEqualTo(sent.hash);
        assertThat(sent.connectionsHeld).as("a database connection while it arrives").isFalse();
        try (var left = Files.newDirectoryStream(uploadTempDirectory.path(), "{upload_*.tmp,v2-put-*.body}")) {
            assertThat(left).isEmpty();
        }
    }

    private void assertDownloads(HttpRequest.Builder request, Sent sent) throws Exception {
        HttpResponse<InputStream> whole = client.send(request.copy().GET().build(), BodyHandlers.ofInputStream());
        assertThat(whole.statusCode()).isEqualTo(200);
        assertThat(whole.headers().firstValueAsLong("Content-Length")).hasValue(sent.size);
        try (InputStream in = whole.body()) {
            // Nobody reads yet, so the server is still sending: a connection held for the transfer would stay.
            assertThat(connectionsStayHeld()).as("a database connection while it is sent").isFalse();
            assertThat(hashOf(in)).isEqualTo(sent.hash);
        }
        long from = sent.size - 100;
        // Never read into memory unasked: without ranges the answer is the whole file.
        HttpResponse<InputStream> end = client.send(request.copy().header("Range", "bytes=" + from + "-").GET().build(),
                BodyHandlers.ofInputStream());
        try (InputStream in = end.body()) {
            if (end.statusCode() == 206) {
                assertThat(in.readAllBytes()).isEqualTo(new Pattern8(from, sent.size).readAllBytes());
            } else {
                assertThat(request.build().uri().getPath()).as("the drive serves no ranges").startsWith("/dav/");
            }
        }
    }

    /** One in use for a moment is another piece of work - the record of a download, a scheduled one. */
    private boolean connectionsStayHeld() {
        long until = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (connections.getHikariPoolMXBean().getActiveConnections() > 0) {
            if (System.nanoTime() > until) {
                return true;
            }
            java.util.concurrent.locks.LockSupport.parkNanos(20_000_000);
        }
        return false;
    }

    private static void report(String what, long bytes, long began) {
        Duration took = Duration.ofNanos(System.nanoTime() - began);
        Runtime runtime = Runtime.getRuntime();
        System.out.printf(Locale.ROOT, "LARGE %s: %.2f GiB in %d s, %.0f MB/s; heap %d of at most %d MB%n", what, bytes / (double) GIB,
                took.toSeconds(), bytes / 1e6 / Math.max(1, took.toMillis()) * 1000,
                (runtime.totalMemory() - runtime.freeMemory()) / MIB, runtime.maxMemory() / MIB);
    }

    // ---------------------------------------------------------------- a file that is made as it is read

    /** A text every eight bytes of which say where they are: a piece missing, doubled or moved changes it. */
    private static final class Pattern8 extends InputStream {

        private static final byte[] DIGITS = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

        private long position;
        private final long end;

        private Pattern8(long from, long end) {
            this.position = from;
            this.end = end;
        }

        private static byte at(long position) {
            long word = position >>> 3;
            return DIGITS[(int) (word >>> (4 * (7 - (position & 7)))) & 15];
        }

        @Override
        public int read() {
            return position < end ? at(position++) : -1;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (position >= end) {
                return -1;
            }
            int count = (int) Math.min(length, end - position);
            for (int i = 0; i < count; i++) {
                buffer[offset + i] = at(position + i);
            }
            position += count;
            return count;
        }
    }

    /** One upload: its hash is taken as it goes out, and half way the connections in use are looked at. */
    private final class Sent {

        private final long size;
        private volatile String hash;
        private volatile boolean connectionsHeld;

        private Sent(long size) {
            this.size = size;
        }

        private BodyPublisher publisher() {
            return BodyPublishers.fromPublisher(BodyPublishers.ofInputStream(this::open), size);
        }

        private InputStream open() {
            MessageDigest digest = sha256();
            return new DigestInputStream(new Pattern8(0, size), digest) {
                private long sent;

                @Override
                public int read(byte[] buffer, int offset, int length) throws IOException {
                    int read = super.read(buffer, offset, length);
                    if (read > 0) {
                        if (sent < size / 2 && sent + read >= size / 2 && !othersMayBeStoring()) {
                            connectionsHeld = connectionsStayHeld();
                        }
                        sent += read;
                        if (sent == size) {
                            hash = HexFormat.of().formatHex(digest.digest());
                        }
                    }
                    return read;
                }
            };
        }
    }

    /** Uploads sent together are not half way together: one of them may be on its way to the storage by then. */
    private boolean othersMayBeStoring() {
        try (var spooled = Files.newDirectoryStream(uploadTempDirectory.path(), "{upload_*.tmp,v2-put-*.body}")) {
            int count = 0;
            for (Path ignored : spooled) {
                count++;
            }
            return count > 1;
        } catch (IOException e) {
            return false;
        }
    }

    private static String hashOf(InputStream in) throws IOException {
        DigestInputStream hashed = new DigestInputStream(in, sha256());
        hashed.transferTo(OutputStream.nullOutputStream());
        return HexFormat.of().formatHex(hashed.getMessageDigest().digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- requests

    private static BodyPublisher form(Map<String, String> fields, String fileField, String fileName, Sent sent) {
        StringBuilder head = new StringBuilder();
        fields.forEach((name, value) -> head.append("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"").append(name)
                .append("\"\r\n\r\n").append(value).append("\r\n"));
        head.append("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"").append(fileField).append("\"; filename=\"")
                .append(fileName).append("\"\r\nContent-Type: text/plain\r\n\r\n");
        byte[] before = head.toString().getBytes(StandardCharsets.US_ASCII);
        byte[] after = ("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        return BodyPublishers.fromPublisher(BodyPublishers.concat(BodyPublishers.ofByteArray(before), sent.publisher(),
                BodyPublishers.ofByteArray(after)), before.length + sent.size + after.length);
    }

    private ApiKeyCreatedDTO key(ApiKeyKind kind) {
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("large " + TestData.nextSequence());
        request.setKind(kind);
        request.setFolderGrants(List.of(folder.getId() + ":WRITE"));
        return apiKeyService.create(request, owner.getId());
    }

    private void signIn() throws Exception {
        String fields = "username=" + encode(owner.getUsername()) + "&password=" + encode(PASSWORD) + "&_csrf=";
        client.send(request("/login").header("Content-Type", "application/x-www-form-urlencoded")
                .POST(BodyPublishers.ofString(fields + encode(token("/login")))).build(), BodyHandlers.discarding());
    }

    private String token(String page) throws Exception {
        Matcher token = CSRF.matcher(client.send(request(page).header("Accept", "text/html").GET().build(), BodyHandlers.ofString()).body());
        assertThat(token.find()).as("%s carries a token", page).isTrue();
        return token.group(1);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private int status(HttpRequest.Builder request) throws Exception {
        return client.send(request.build(), BodyHandlers.discarding()).statusCode();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}

package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.s3api.S3Controller;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.OutputStream;
import java.net.CookieManager;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * A server with no temporary room refuses an upload by every way in, in the words of each and before it is written,
 * and takes it again once there is room (roadmap 13.21). Against a real Tomcat: it is Tomcat that writes a form.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "spring.servlet.multipart.location=./target/upload-space-test",
        "spring.servlet.multipart.max-file-size=8MB",
        "spring.servlet.multipart.max-request-size=9MB",
        "server.tomcat.max-swallow-size=9MB",
        "filemanagement.webdav.enabled=true"})
class UploadSpaceWebTest extends DatabaseSupport {

    private static final int MB = 1024 * 1024;
    private static final long PLENTY = 1L << 40;
    /** More than the server reads by itself of a request it has answered already: a browser cut off there shows no answer. */
    private static final int LARGE = 5 * MB;
    private static final Pattern CSRF = Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"");
    private static final String PASSWORD = "Upload-Space-Test-1";
    private static final String BOUNDARY = "the-boundary";

    private static final AtomicLong FREE = new AtomicLong(PLENTY);
    private static final AtomicInteger ASKED = new AtomicInteger();

    @TestConfiguration
    static class Disk {
        @Bean
        @Primary
        UploadSpace testedUploadSpace(UploadTempDirectory directory) {
            return new UploadSpace(directory.path(), 0, () -> {
                ASKED.incrementAndGet();
                return FREE.get();
            });
        }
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
    private PasswordEncoder passwordEncoder;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private javax.sql.DataSource dataSource;

    private User owner;
    private Folder folder;
    private boolean adminRoleIsMine;
    private HttpClient browser;

    @BeforeEach
    void setUp() {
        FREE.set(PLENTY);
        owner = TestData.user();
        owner.setPassword(passwordEncoder.encode(PASSWORD));
        owner.getRoles().add(roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName()).orElseGet(() -> {
            adminRoleIsMine = true;
            return roleRepository.save(TestData.role(FixedRole.ADMIN.roleName()));
        }));
        owner = userRepository.save(owner);
        long n = TestData.nextSequence();
        folder = FolderFixture.category(folderRepository, owner, "Space" + n, tagGroupRepository.save(TestData.tagGroup(owner, "sp" + n)));
        jdbc.update("INSERT INTO user_folder (user_id, folder_id, permission) VALUES (?, ?, 'WRITE')", owner.getId(), folder.getId());
        browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @AfterEach
    void leaveNothingBehind() {
        browser.close();
        FREE.set(PLENTY);
        if (adminRoleIsMine) {
            int role = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName()).orElseThrow().getId();
            jdbc.update("DELETE FROM user_role WHERE role_id = ?", role);
            jdbc.update("DELETE FROM role WHERE id = ?", role);
        }
    }

    @Test
    @DisplayName("a page's form: a 503 in Persian, read to its end first so that the browser shows it; then taken")
    void aForm() throws Exception {
        String token = signIn();
        FREE.set(LARGE / 2);
        HttpResponse<String> refused = send(form("/files", "large", LARGE, token).header("Accept", "text/html"));
        assertThat(refused.statusCode()).isEqualTo(503);
        assertThat(refused.headers().firstValue("Retry-After")).contains("60");
        assertThat(refused.body()).contains("فضای موقت سرور").contains("error-detail");
        assertThat(stored("large")).isZero();
        assertThat(uploadsOnDisk()).isEmpty();

        FREE.set(PLENTY);
        assertThat(send(form("/files", "large", LARGE, token).header("Accept", "text/html")).statusCode()).isEqualTo(200);
        assertThat(stored("large")).isEqualTo(1);
        assertThat(uploadsOnDisk()).isEmpty();
    }

    @Test
    @DisplayName("a form with a file from nobody signed in is not written: no room is asked for, and it goes to the login page")
    void nobodySignedIn() throws Exception {
        int asked = ASKED.get();
        HttpResponse<String> answer = send(form("/files", "anonymous", LARGE, "x").header("Accept", "text/html"));
        assertThat(answer.statusCode()).isEqualTo(302);
        assertThat(answer.headers().firstValue("Location").orElseThrow()).endsWith("/login");
        assertThat(send(form("/files", "anonymous", LARGE, "x").header("X-Requested-With", "XMLHttpRequest")).statusCode()).isEqualTo(401);
        assertThat(send(form("/api/v1/files", "anonymous", 1000, "x")).statusCode()).isEqualTo(401);
        assertThat(ASKED).hasValue(asked);
        assertThat(uploadsOnDisk()).isEmpty();
    }

    @Test
    @DisplayName("the address refused forms are answered at says nothing by itself")
    void theRefusalAlone() throws Exception {
        signIn();
        assertThat(send(request("/upload-refused").GET()).statusCode()).isEqualTo(404);
    }

    @Test
    @DisplayName("v1 and v2: a 503 with Retry-After, in English; then taken")
    void theApi() throws Exception {
        String key = "Bearer " + key(ApiKeyKind.V1).credential();
        for (boolean room : List.of(false, true)) {
            FREE.set(room ? PLENTY : LARGE / 2);
            HttpResponse<String> v1 = send(form("/api/v1/files", "one", LARGE, null).header("Authorization", key).header("Accept", "application/json"));
            HttpResponse<String> v2 = send(request("/api/v2/" + folder.getName() + "/two/two.txt").header("Authorization", key)
                    .header("Content-Type", "text/plain").PUT(HttpRequest.BodyPublishers.ofByteArray(text(LARGE))));
            if (room) {
                assertThat(v1.statusCode()).isEqualTo(200);
                assertThat(v2.statusCode()).isEqualTo(201);
            } else {
                assertThat(List.of(v1, v2)).allSatisfy(answer -> {
                    assertThat(answer.statusCode()).isEqualTo(503);
                    assertThat(answer.headers().firstValue("Retry-After")).contains("60");
                    assertThat(answer.body()).contains("UploadSpace").contains("no temporary room for this upload");
                });
                assertThat(stored("one") + stored("two")).isZero();
            }
            assertThat(uploadsOnDisk()).isEmpty();
        }
    }

    @Test
    @DisplayName("S3: ServiceUnavailable for an object and for a part, which a client sends again; the drive: 507")
    void s3AndTheDrive() throws Exception {
        ApiKeyCreatedDTO key = key(ApiKeyKind.S3);
        String bucket = folder.getName().toLowerCase(Locale.ROOT);
        try (S3Client s3 = S3Client.builder().endpointOverride(URI.create("http://localhost:" + port + S3Controller.MOUNT))
                .region(Region.US_EAST_1).forcePathStyle(true).overrideConfiguration(o -> o.retryStrategy(AwsRetryStrategy.doNotRetry()))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(key.keyId(), key.credential())))
                .build()) {
            String upload = s3.createMultipartUpload(r -> r.bucket(bucket).key("parts.txt")).uploadId();
            FREE.set(500);
            assertUnavailable(() -> s3.putObject(r -> r.bucket(bucket).key("a.txt"), RequestBody.fromBytes(text(1000))));
            assertUnavailable(() -> s3.uploadPart(r -> r.bucket(bucket).key("parts.txt").uploadId(upload).partNumber(1),
                    RequestBody.fromBytes(text(1000))));
            assertThat(drive("d.txt")).isEqualTo(507);
            assertThat(stored("a") + stored("d")).isZero();

            FREE.set(PLENTY);
            s3.putObject(r -> r.bucket(bucket).key("a.txt"), RequestBody.fromBytes(text(1000)));
            s3.uploadPart(r -> r.bucket(bucket).key("parts.txt").uploadId(upload).partNumber(1), RequestBody.fromBytes(text(1000)));
            s3.abortMultipartUpload(r -> r.bucket(bucket).key("parts.txt").uploadId(upload));
            assertThat(drive("d.txt")).isEqualTo(201);
        }
    }

    @Test
    @DisplayName("a form still arriving holds its room: what does not fit beside it is refused until it ends, or its sender goes")
    void besideOneArriving() throws Exception {
        String key = "Bearer " + key(ApiKeyKind.V1).credential();
        FREE.set(8L * MB);
        try (Socket slow = new Socket("localhost", port)) {
            byte[] whole = body("slow", 6 * MB, null);
            OutputStream out = slow.getOutputStream();
            out.write(("POST /api/v1/files HTTP/1.1\r\nHost: localhost\r\nAuthorization: " + key
                    + "\r\nContent-Type: multipart/form-data; boundary=" + BOUNDARY + "\r\nContent-Length: " + whole.length
                    + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(whole, 0, 3 * MB);
            out.flush();
            // Tomcat writes it under the name this application counts and cleans up by.
            await().atMost(Duration.ofSeconds(10)).until(() -> sizeOf("upload_*.tmp") > 2L * MB);
            FREE.set(5L * MB);

            assertThat(v2(key, "beside", 3 * MB)).isEqualTo(503);
            assertThat(v2(key, "small", 1000)).isEqualTo(201);
        }
        FREE.set(8L * MB);
        await().atMost(Duration.ofSeconds(10)).until(() -> v2(key, "after", 7 * MB) == 201);
        assertThat(uploadsOnDisk()).isEmpty();
        assertThat(stored("slow")).isZero();
    }

    @Test
    @DisplayName("a client that asks before it sends gets the refusal, and is told to go on only when it is taken")
    void askedBeforeSending() throws Exception {
        String key = "Bearer " + key(ApiKeyKind.V1).credential();
        FREE.set(1000);
        assertThat(firstAnswer(key, 5 * MB)).startsWith("HTTP/1.1 503");
        FREE.set(PLENTY);
        assertThat(firstAnswer(key, 5 * MB)).startsWith("HTTP/1.1 100");
    }

    private String firstAnswer(String key, int length) throws Exception {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(("PUT /api/v2/" + folder.getName() + "/asked/asked.txt HTTP/1.1\r\nHost: localhost\r\n"
                    + "Authorization: " + key + "\r\nContent-Type: text/plain\r\nContent-Length: " + length
                    + "\r\nExpect: 100-continue\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            return new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
        }
    }

    @Test
    @DisplayName("the first files of a new folder at the same time: the second waits for the first's tag and is stored too")
    void theFirstFilesOfAFolder() throws Exception {
        String key = "Bearer " + key(ApiKeyKind.V1).credential();
        try (var first = dataSource.getConnection(); var insert = first.createStatement();
             var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            first.setAutoCommit(false);
            insert.execute("INSERT INTO tag (group_id, name, title, enabled, created_at) SELECT tag_group_id, name, name, 1, now()"
                    + " FROM folder WHERE id = " + folder.getId());
            var second = pool.submit(() -> send(form("/api/v1/files", "second", 1000, null).header("Authorization", key)).statusCode());
            try {
                await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject(
                        "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE 'insert into tag%'", Integer.class) > 0);
            } finally {
                first.commit();
                first.setAutoCommit(true);
            }
            assertThat(second.get()).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM tag WHERE group_id = (SELECT tag_group_id FROM folder WHERE id = ?)",
                Integer.class, folder.getId())).isEqualTo(1);
    }

    // ---------------------------------------------------------------- helpers

    private static void assertUnavailable(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(S3Exception.class, e -> {
            assertThat(e.statusCode()).isEqualTo(503);
            assertThat(e.awsErrorDetails().errorCode()).isEqualTo("ServiceUnavailable");
        });
    }

    private int drive(String name) throws Exception {
        String basic = Base64.getEncoder().encodeToString((owner.getUsername() + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        return send(request("/dav/" + folder.getName() + "/" + name).header("Authorization", "Basic " + basic)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(text(1000)))).statusCode();
    }

    private int v2(String key, String title, int size) throws Exception {
        return send(request("/api/v2/" + folder.getName() + "/" + title + "/" + title + ".txt").header("Authorization", key)
                .header("Content-Type", "text/plain").PUT(HttpRequest.BodyPublishers.ofByteArray(text(size)))).statusCode();
    }

    private ApiKeyCreatedDTO key(ApiKeyKind kind) {
        ApiKeyDTO request = new ApiKeyDTO();
        request.setTitle("space " + TestData.nextSequence());
        request.setKind(kind);
        request.setFolderGrants(List.of(folder.getId() + ":WRITE"));
        return apiKeyService.create(request, owner.getId());
    }

    /** @return the token of the signed-in session */
    private String signIn() throws Exception {
        String fields = "username=" + encode(owner.getUsername()) + "&password=" + encode(PASSWORD) + "&_csrf=";
        send(request("/login").header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(fields + encode(token("/login")))));
        return token("/files/create");
    }

    private String token(String page) throws Exception {
        Matcher token = CSRF.matcher(send(request(page).header("Accept", "text/html").GET()).body());
        assertThat(token.find()).as("%s carries a token", page).isTrue();
        return token.group(1);
    }

    private HttpRequest.Builder form(String path, String title, int size, String csrf) {
        return request(path).header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body(title, size, csrf)));
    }

    private byte[] body(String title, int size, String csrf) {
        StringBuilder form = new StringBuilder();
        field(form, "description", "x");
        field(form, "fileName", title + ".txt");
        field(form, "folderId", String.valueOf(folder.getId()));
        if (csrf != null) {
            field(form, "_csrf", csrf);
        }
        form.append("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"multipartFile\"; filename=\"").append(title)
                .append(".txt\"\r\nContent-Type: text/plain\r\n\r\n").append("x".repeat(size)).append("\r\n--" + BOUNDARY + "--\r\n");
        return form.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static void field(StringBuilder form, String name, String value) {
        form.append("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n").append(value).append("\r\n");
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(30));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return browser.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static byte[] text(int size) {
        return "x".repeat(size).getBytes(StandardCharsets.US_ASCII);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private int stored(String name) {
        return jdbc.queryForObject("SELECT count(*) FROM file_info WHERE folder_id = ? AND file_name = ?", Integer.class, folder.getId(), name);
    }

    private long sizeOf(String glob) throws Exception {
        long size = 0;
        try (var files = Files.newDirectoryStream(uploadTempDirectory.path(), glob)) {
            for (Path file : files) {
                size += Files.size(file);
            }
        }
        return size;
    }

    private List<Path> uploadsOnDisk() throws Exception {
        try (var files = Files.newDirectoryStream(uploadTempDirectory.path(), "{upload_*.tmp,v2-put-*.body}")) {
            List<Path> found = new java.util.ArrayList<>();
            files.forEach(found::add);
            return found;
        }
    }
}

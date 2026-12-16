package com.hnp.filemanagement.identity.signin;

import com.hnp.filemanagement.identity.domain.ApiKeyCreatedDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyDTO;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.ApiKeyRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.s3api.SigV4;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Issue 126: every refused V1 API key and S3 key authentication attempt is recorded in
 * {@code sign_in_event} (channels {@code KEY} and {@code S3}) with its key id, client address and
 * refusal reason - never its secret, never linked to {@code app_user}. Successful calls stay unrecorded.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ApiKeySignInAuditTest extends DatabaseSupport {

    private static final DateTimeFormatter AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ApiKeyService apiKeyService;
    @Autowired
    private ApiKeyRepository apiKeyRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private SignInRecorder recorder;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private Clock clock;

    private User owner;

    @BeforeEach
    void setUp() {
        owner = userRepository.save(TestData.user());
    }

    @Test
    @DisplayName("V1 bearer key refusals are recorded with channel KEY and reason, never the secret; successes are not")
    void bearerKeyRefusalsAndSuccess() throws Exception {
        ApiKeyCreatedDTO active = createKey("active-v1", ApiKeyKind.V1);
        ApiKeyCreatedDTO revoked = createKey("revoked-v1", ApiKeyKind.V1);
        apiKeyService.revoke(revoked.id(), owner.getId());
        ApiKeyCreatedDTO disabled = createKey("disabled-v1", ApiKeyKind.V1);
        apiKeyService.changeEnabled(disabled.id(), false, owner.getId());
        ApiKeyCreatedDTO expired = createKey("expired-v1", ApiKeyKind.V1);
        jdbc.update("UPDATE api_key SET expires_at = now() - interval '1 hour' WHERE id = ?", expired.id());

        // Valid key succeeds and records NO sign_in_event row.
        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + active.credential())
                        .with(from("10.1.0.1")))
                .andExpect(status().isOk());
        assertThat(eventsForKey(active.keyId())).isEmpty();

        // Wrong secret: records keyId and BAD_CREDENTIALS, never the wrong secret.
        String wrongSecret = "super-secret-value-" + TestData.nextSequence();
        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer fmk_" + active.keyId() + "_" + wrongSecret)
                        .with(from("10.1.0.2")))
                .andExpect(status().isUnauthorized());
        List<Map<String, Object>> badSecretRows = eventsForKey(active.keyId());
        assertThat(badSecretRows).hasSize(1);
        assertThat(badSecretRows.getFirst())
                .containsEntry("event", "SIGN_IN_FAILED")
                .containsEntry("channel", "KEY")
                .containsEntry("reason", "BAD_CREDENTIALS")
                .containsEntry("address", "10.1.0.2")
                .containsEntry("user_id", null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sign_in_event WHERE username LIKE ?",
                Integer.class, "%" + wrongSecret + "%")).isZero();

        // Unknown key id.
        String unknownKeyId = "deadbeef" + TestData.nextSequence();
        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer fmk_" + unknownKeyId + "_anything")
                        .with(from("10.1.0.3")))
                .andExpect(status().isUnauthorized());
        assertThat(eventsForKey(unknownKeyId)).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("channel", "KEY").containsEntry("reason", "UNKNOWN_KEY"));

        // Revoked, disabled, expired.
        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + revoked.credential())
                        .with(from("10.1.0.4")))
                .andExpect(status().isUnauthorized());
        assertThat(eventsForKey(revoked.keyId())).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("channel", "KEY").containsEntry("reason", "REVOKED"));

        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + disabled.credential())
                        .with(from("10.1.0.5")))
                .andExpect(status().isUnauthorized());
        assertThat(eventsForKey(disabled.keyId())).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("channel", "KEY").containsEntry("reason", "DISABLED"));

        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired.credential())
                        .with(from("10.1.0.6")))
                .andExpect(status().isUnauthorized());
        assertThat(eventsForKey(expired.keyId())).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("channel", "KEY").containsEntry("reason", "EXPIRED"));

        // Malformed bearer: recorded with MALFORMED and NULL username (raw bearer never stored).
        String malformedToken = "raw-not-a-key-" + TestData.nextSequence();
        mockMvc.perform(get("/api/v1/files/health-test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + malformedToken)
                        .with(from("10.1.0.7")))
                .andExpect(status().isUnauthorized());
        recorder.flush();
        assertThat(jdbc.queryForList(
                "SELECT channel, reason, username FROM sign_in_event WHERE address = '10.1.0.7' AND channel = 'KEY'"))
                .singleElement()
                .satisfies(row -> assertThat(row).containsEntry("reason", "MALFORMED").containsEntry("username", null));
    }

    @Test
    @DisplayName("S3 key refusals are recorded with channel S3 and reason; /settings/sign-ins renders KEY and S3 rows")
    void s3KeyRefusalsAndPage() throws Exception {
        ApiKeyCreatedDTO active = createKey("active-s3", ApiKeyKind.S3);
        ApiKeyCreatedDTO revoked = createKey("revoked-s3", ApiKeyKind.S3);
        apiKeyService.revoke(revoked.id(), owner.getId());

        // Bad signature on an active S3 key -> BAD_SIGNATURE.
        String nowAmz = AMZ_DATE.format(Instant.now(clock));
        String date = nowAmz.substring(0, 8);
        mockMvc.perform(get("/s3/")
                        .header("Host", "localhost")
                        .header("x-amz-date", nowAmz)
                        .header("x-amz-content-sha256", SigV4.EMPTY_SHA256)
                        .header(HttpHeaders.AUTHORIZATION, "AWS4-HMAC-SHA256 Credential=" + active.keyId()
                                + "/" + date + "/us-east-1/s3/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature="
                                + "0".repeat(64))
                        .with(from("10.2.0.1")))
                .andExpect(status().isForbidden());
        assertThat(eventsForKey(active.keyId())).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("channel", "S3").containsEntry("reason", "BAD_SIGNATURE")
                        .containsEntry("user_id", null));

        // Unknown S3 key -> UNKNOWN_KEY.
        String unknown = "FMUNKNOWN" + TestData.nextSequence();
        mockMvc.perform(get("/s3/")
                        .header("Host", "localhost")
                        .header("x-amz-date", nowAmz)
                        .header("x-amz-content-sha256", SigV4.EMPTY_SHA256)
                        .header(HttpHeaders.AUTHORIZATION, "AWS4-HMAC-SHA256 Credential=" + unknown
                                + "/" + date + "/us-east-1/s3/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature="
                                + "0".repeat(64))
                        .with(from("10.2.0.2")))
                .andExpect(status().isForbidden());
        assertThat(eventsForKey(unknown)).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("channel", "S3").containsEntry("reason", "UNKNOWN_KEY"));

        // Revoked S3 key -> REVOKED.
        mockMvc.perform(get("/s3/")
                        .header("Host", "localhost")
                        .header("x-amz-date", nowAmz)
                        .header("x-amz-content-sha256", SigV4.EMPTY_SHA256)
                        .header(HttpHeaders.AUTHORIZATION, "AWS4-HMAC-SHA256 Credential=" + revoked.keyId()
                                + "/" + date + "/us-east-1/s3/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature="
                                + "0".repeat(64))
                        .with(from("10.2.0.3")))
                .andExpect(status().isForbidden());
        assertThat(eventsForKey(revoked.keyId())).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("channel", "S3").containsEntry("reason", "REVOKED"));

        // Valid signed S3 request succeeds and adds NO new event for active key.
        String host = "localhost";
        Map<String, List<String>> headers = Map.of(
                "host", List.of(host),
                "x-amz-content-sha256", List.of(SigV4.EMPTY_SHA256),
                "x-amz-date", List.of(nowAmz));
        String scope = date + "/us-east-1/s3/aws4_request";
        String canonical = SigV4.canonicalRequest("GET", "/s3/", null, headers,
                List.of("host", "x-amz-content-sha256", "x-amz-date"), SigV4.EMPTY_SHA256, null);
        byte[] signingKey = SigV4.signingKey(active.credential(), date, "us-east-1", "s3");
        String signature = SigV4.signature(signingKey, SigV4.stringToSign(nowAmz, scope, canonical));
        mockMvc.perform(get("/s3/")
                        .header("Host", host)
                        .header("x-amz-date", nowAmz)
                        .header("x-amz-content-sha256", SigV4.EMPTY_SHA256)
                        .header(HttpHeaders.AUTHORIZATION, "AWS4-HMAC-SHA256 Credential=" + active.keyId() + "/" + scope
                                + ", SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature=" + signature)
                        .with(from("10.2.0.4")))
                .andExpect(status().isOk());
        assertThat(eventsForKey(active.keyId())).as("valid S3 call adds no row").hasSize(1);

        // /settings/sign-ins renders the S3 refusal cleanly with its channel badge and Persian reason.
        String page = mockMvc.perform(get("/settings/sign-ins").param("name", revoked.keyId())
                        .with(user(viewer())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains(revoked.keyId(), "کلید S3", "کلید باطل‌شده")
                .doesNotContain("??", "حسابی با این نام نیست");
    }

    private ApiKeyCreatedDTO createKey(String title, ApiKeyKind kind) {
        ApiKeyDTO dto = new ApiKeyDTO();
        dto.setTitle(title + "-" + TestData.nextSequence());
        dto.setKind(kind);
        return apiKeyService.create(dto, owner.getId());
    }

    private List<Map<String, Object>> eventsForKey(String keyId) {
        recorder.flush();
        return jdbc.queryForList("SELECT * FROM sign_in_event WHERE username = ? ORDER BY id", keyId);
    }

    private static RequestPostProcessor from(String address) {
        return request -> {
            request.setRemoteAddr(address);
            request.addHeader(HttpHeaders.USER_AGENT, "TestClient/1.0");
            return request;
        };
    }

    private UserDetailsImpl viewer() {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(owner.getId());
        principal.setUsername(owner.getUsername());
        principal.setPassword("irrelevant");
        principal.setEnabled(1);
        principal.setState(0);
        principal.setLoginType(1);
        principal.setPermissions(List.of(PermissionEnum.SIGN_IN_HISTORY_PAGE));
        return principal;
    }
}

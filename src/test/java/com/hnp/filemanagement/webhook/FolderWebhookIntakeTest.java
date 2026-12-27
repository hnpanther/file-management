package com.hnp.filemanagement.webhook;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end integration tests for Roadmap 13.20 generic Folder-to-Webhook file push &
 * per-file JSON response storage:
 * any file type (PDF, Excel, etc.) uploaded into a configured folder is posted as multipart/form-data
 * to the configured webhook URL and its JSON response is stored on the file and rendered on the
 * file detail page.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "filemanagement.webhooks.allowed-hosts=127.0.0.1,localhost",
        "filemanagement.folder-access.enabled=false"
})
class FolderWebhookIntakeTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private FolderWebhookService folderWebhookService;
    @Autowired
    private FolderWebhookRuleRepository ruleRepository;
    @Autowired
    private FileWebhookResponseRepository responseRepository;
    @Autowired
    private FileService fileService;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private WebhookSecrets secrets;
    @Autowired
    private WebhookSecretSealer sealer;
    @Autowired
    private FolderWebhookDispatcher dispatcher;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private HttpServer server;
    private String receiverUrl;
    private final AtomicInteger responseStatus = new AtomicInteger(200);
    private volatile String responseBody = "{\"approved\":true,\"invoiceNo\":\"INV-2026-42\",\"tags\":[\"pdf\",\"verified\"]}";
    private final List<CapturedRequest> captured = new CopyOnWriteArrayList<>();

    private User admin;
    private User unprivileged;
    private FolderFixture.Chain chain;
    private Folder watchedFolder;
    private Folder childOfWatched;
    private Folder unwatchedFolder;

    record CapturedRequest(String method, String contentType, String authHeader, String signatureHeader, byte[] body) {
    }

    @BeforeEach
    void setUp() throws IOException {
        captured.clear();
        responseStatus.set(200);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/intake", this::handleIntake);
        server.start();
        receiverUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/intake";

        Role adminRole = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> {
                    Role r = new Role();
                    r.setRoleName(FixedRole.ADMIN.roleName());
                    return roleRepository.save(r);
                });

        admin = TestData.user();
        admin.setRoles(Set.of(adminRole));
        userRepository.save(admin);

        unprivileged = TestData.user();
        userRepository.save(unprivileged);

        chain = FolderFixture.chain(folderRepository, tagGroupRepository, admin);
        watchedFolder = FolderFixture.tag(folderRepository, chain.subCategory(), admin, "Watched-" + TestData.nextSequence());
        childOfWatched = FolderFixture.tag(folderRepository, watchedFolder, admin, "Sub-" + TestData.nextSequence());
        unwatchedFolder = FolderFixture.tag(folderRepository, chain.subCategory(), admin, "Other-" + TestData.nextSequence());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        responseRepository.deleteAll();
        ruleRepository.deleteAll();
    }

    private void handleIntake(HttpExchange exchange) throws IOException {
        byte[] reqBody = exchange.getRequestBody().readAllBytes();
        captured.add(new CapturedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("X-FM-Signature"),
                reqBody));
        byte[] respBytes = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(responseStatus.get(), respBytes.length);
        exchange.getResponseBody().write(respBytes);
        exchange.close();
    }

    @Test
    @DisplayName("Multipart intake only sends new Excel files satisfying the size and role filters")
    void filteredExcelIntake() throws Exception {
        byte[] bytes = TestData.bytesFor("budget.xlsx");
        int role = admin.getRoles().iterator().next().getId();
        mockMvc.perform(post("/settings/folder-webhooks").with(user(principalOf(admin, PermissionEnum.ADMIN)))
                .with(csrf()).param("name", "Excel intake").param("url", receiverUrl)
                .param("folderId", watchedFolder.getId().toString()).param("extensions", ".XLSX,xls")
                .param("uploadKind", "NEW_FILE").param("actorRoleId", String.valueOf(role))
                .param("maxBytes", String.valueOf(bytes.length))).andExpect(status().is3xxRedirection());
        for (String name : List.of("letter.docx", "larger-budget.xlsx", "budget.xlsx")) {
            FileInfoDTO dto = new FileInfoDTO();
            dto.setFolderId(watchedFolder.getId());
            dto.setDescription("Intake");
            dto.setMultipartFile(new MockMultipartFile("file", name, "application/octet-stream", TestData.bytesFor(name)));
            var saved = fileService.createNewFile(dto, admin.getId(), FileService.PRIVATE);
            if ("budget.xlsx".equals(name)) {
                assertThat(awaitCompleted(saved.getFileInfoId(), 1)).hasSize(1);
            } else {
                assertThat(folderWebhookService.listResponsesForFile(saved.getFileInfoId())).isEmpty();
            }
        }
        assertThat(captured).hasSize(1);
        assertThat(new String(captured.getFirst().body(), StandardCharsets.ISO_8859_1)).contains("budget.xlsx");
    }

    @Test
    @DisplayName("Uploading PDF and Excel files into a watched folder dispatches bytes via multipart/form-data and stores JSON response on file")
    void pdfAndExcelUploadsDispatchAndStoreJsonResponse() throws Exception {
        // Create rule with includeSubfolders = true, custom auth header, and HMAC secret.
        mockMvc.perform(post("/settings/folder-webhooks")
                        .with(user(principalOf(admin, PermissionEnum.ADMIN)))
                        .with(csrf())
                        .param("name", "Generic Document Intake")
                        .param("folderId", String.valueOf(watchedFolder.getId()))
                        .param("includeSubfolders", "true")
                        .param("url", receiverUrl)
                        .param("authHeaderName", "Authorization")
                        .param("authHeaderValue", "Bearer test-token-123")
                        .param("signingSecret", "top-secret-hmac")
                        .param("timeoutSeconds", "15"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings/folder-webhooks"));

        // 1) Upload a PDF into watchedFolder.
        byte[] pdfBytes = TestData.bytesFor("invoice.pdf");
        FileInfoDTO pdfDto = new FileInfoDTO();
        pdfDto.setFolderId(watchedFolder.getId());
        pdfDto.setDescription("Invoice PDF");
        pdfDto.setMultipartFile(new MockMultipartFile("file", "invoice.pdf", "application/pdf", pdfBytes));
        FileDetailsDTO savedPdf = fileService.createNewFile(pdfDto, admin.getId(), FileService.PRIVATE);

        List<FolderWebhookService.ResponseView> pdfResponses = awaitCompleted(savedPdf.getFileInfoId(), 1);
        assertThat(pdfResponses).hasSize(1);
        FolderWebhookService.ResponseView pdfResp = pdfResponses.getFirst();
        assertThat(pdfResp.status()).isEqualTo("SUCCESS");
        assertThat(pdfResp.httpStatus()).isEqualTo(200);
        assertThat(pdfResp.responseJson()).contains("\"invoiceNo\" : \"INV-2026-42\"").contains("\"approved\" : true");

        assertThat(captured).hasSize(1);
        CapturedRequest req = captured.getFirst();
        assertThat(req.method()).isEqualTo("POST");
        assertThat(req.contentType()).startsWith("multipart/form-data; boundary=");
        assertThat(req.authHeader()).isEqualTo("Bearer test-token-123");
        assertThat(req.signatureHeader()).startsWith("sha256=");
        String reqText = new String(req.body(), StandardCharsets.ISO_8859_1);
        assertThat(reqText).contains("filename=\"invoice.pdf\"");
        assertThat(reqText).contains(new String(pdfBytes, StandardCharsets.ISO_8859_1));

        // File detail page renders the stored JSON response!
        mockMvc.perform(get("/files/file-info/{id}", savedPdf.getFileInfoId())
                        .with(user(principalOf(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("INV-2026-42")))
                .andExpect(content().string(containsString("Generic Document Intake")));

        // JSON read endpoint returns the stored response cleanly!
        mockMvc.perform(get("/resource/folder-webhooks/files/{id}", savedPdf.getFileInfoId())
                        .with(user(principalOf(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("INV-2026-42")));

        // 2) Upload an Excel file into a SUBFOLDER (childOfWatched) — also triggers because includeSubfolders=true!
        responseBody = "{\"fileType\":\"excel\",\"status\":\"indexed\",\"sheetCount\":3}";
        byte[] xlsxBytes = TestData.bytesFor("budget.xlsx");
        FileInfoDTO xlsxDto = new FileInfoDTO();
        xlsxDto.setFolderId(childOfWatched.getId());
        xlsxDto.setDescription("Budget Excel");
        xlsxDto.setMultipartFile(new MockMultipartFile("file", "budget.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsxBytes));
        FileDetailsDTO savedXlsx = fileService.createNewFile(xlsxDto, admin.getId(), FileService.PRIVATE);

        List<FolderWebhookService.ResponseView> xlsxResponses = awaitCompleted(savedXlsx.getFileInfoId(), 1);
        assertThat(xlsxResponses).hasSize(1);
        assertThat(xlsxResponses.getFirst().status()).isEqualTo("SUCCESS");
        assertThat(xlsxResponses.getFirst().responseJson()).contains("\"fileType\" : \"excel\"");

        // 3) Upload a new version (V2) of invoice.pdf — also triggers and appends a second JSON response!
        responseBody = "{\"approved\":true,\"versionChecked\":2}";
        FileUploadDTO v2 = new FileUploadDTO();
        v2.setFileId(savedPdf.getFileInfoId());
        v2.setFileName("invoice");
        v2.setType("version");
        v2.setVersion(2);
        v2.setDescription("Updated invoice");
        v2.setFileDetailsDescription("Updated invoice");
        v2.setMultipartFile(new MockMultipartFile("file", "invoice.pdf", "application/pdf", TestData.bytesFor("invoice.pdf")));
        fileService.createNewFileDetails(v2, admin.getId());

        List<FolderWebhookService.ResponseView> afterV2 = awaitCompleted(savedPdf.getFileInfoId(), 2);
        assertThat(afterV2).hasSize(2);
        assertThat(afterV2.getFirst().responseJson()).contains("\"versionChecked\" : 2");

        // 4) Upload into unwatchedFolder — triggers NOTHING!
        FileInfoDTO otherDto = new FileInfoDTO();
        otherDto.setFolderId(unwatchedFolder.getId());
        otherDto.setDescription("Unwatched");
        otherDto.setMultipartFile(new MockMultipartFile("file", "note.pdf", "application/pdf", TestData.bytesFor("note.pdf")));
        FileDetailsDTO savedOther = fileService.createNewFile(otherDto, admin.getId(), FileService.PRIVATE);
        assertThat(folderWebhookService.listResponsesForFile(savedOther.getFileInfoId())).isEmpty();
    }

    @Test
    @DisplayName("A rule's secrets are stored encrypted, those of an earlier release are sealed at start, and both open")
    void secretsAreSealed() {
        var rule = folderWebhookService.createRule("Sealed", watchedFolder.getId(), false, receiverUrl,
                "top-secret-hmac", "X-Token", "receiver-token", 15, admin.getId());
        var stored = ruleRepository.findById(rule.id()).orElseThrow();
        assertThat(stored.getSigningSecret()).startsWith("v1:").doesNotContain("top-secret-hmac");
        assertThat(stored.getAuthHeaderValue()).startsWith("v1:").doesNotContain("receiver-token");
        assertThat(secrets.openFolderSigning(rule.id(), stored.getSigningSecret())).isEqualTo("top-secret-hmac");
        assertThatThrownBy(() -> secrets.openFolderAuth(rule.id(), stored.getSigningSecret()))
                .isInstanceOf(IllegalStateException.class);

        jdbc.update("UPDATE folder_webhook_rule SET signing_secret = 'typed-long-ago' WHERE id = ?", rule.id());
        assertThat(secrets.openFolderSigning(rule.id(), "typed-long-ago")).isEqualTo("typed-long-ago");
        assertThat(sealer.seal()).isEqualTo(1);
        String sealed = jdbc.queryForObject("SELECT signing_secret FROM folder_webhook_rule WHERE id = ?", String.class, rule.id());
        assertThat(sealed).startsWith("v1:");
        assertThat(secrets.openFolderSigning(rule.id(), sealed)).isEqualTo("typed-long-ago");
        assertThat(sealer.seal()).isZero();
        assertThatThrownBy(() -> folderWebhookService.createRule("Long", watchedFolder.getId(), false, receiverUrl,
                "x".repeat(301), null, null, 15, admin.getId())).isInstanceOf(InvalidDataException.class);
    }

    @Test
    @DisplayName("What a stopped process left waiting is sent at the next start; what is over a day old is given up, to be retried by hand")
    void pendingSurvivesARestart() throws Exception {
        responseStatus.set(500);
        folderWebhookService.createRule("Resumed", watchedFolder.getId(), false, receiverUrl, null, null, null, 15, admin.getId());
        List<Integer> files = new java.util.ArrayList<>();
        for (String name : List.of("fresh.pdf", "stale.pdf")) {
            FileInfoDTO dto = new FileInfoDTO();
            dto.setFolderId(watchedFolder.getId());
            dto.setDescription("Resumed");
            dto.setMultipartFile(new MockMultipartFile("file", name, "application/pdf", TestData.bytesFor(name)));
            files.add(fileService.createNewFile(dto, admin.getId(), FileService.PRIVATE).getFileInfoId());
            awaitCompleted(files.getLast(), 1);
        }
        jdbc.update("UPDATE file_webhook_response SET status = 'PENDING', completed_at = NULL WHERE file_info_id IN (?, ?)",
                files.get(0), files.get(1));
        jdbc.update("UPDATE file_webhook_response SET created_at = created_at - interval '2 days' WHERE file_info_id = ?", files.get(1));
        captured.clear();
        responseStatus.set(200);

        dispatcher.resumePending();
        assertThat(awaitCompleted(files.get(0), 1).getFirst().status()).isEqualTo("SUCCESS");
        var stale = folderWebhookService.listResponsesForFile(files.get(1)).getFirst();
        assertThat(stale.status()).isEqualTo("FAILED");
        assertThat(captured).hasSize(1);
    }

    @Test
    @DisplayName("Failed webhook delivery records FAILED status and Retry endpoint re-sends and succeeds")
    void failedDeliveryCanBeRetried() throws Exception {
        folderWebhookService.createRule("Retry Rule", watchedFolder.getId(), false,
                receiverUrl, null, null, null, 15, admin.getId());

        responseStatus.set(500);
        responseBody = "{\"error\":\"downstream unavailable\"}";

        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(watchedFolder.getId());
        dto.setDescription("Failing PDF");
        dto.setMultipartFile(new MockMultipartFile("file", "fail.pdf", "application/pdf", TestData.bytesFor("fail.pdf")));
        FileDetailsDTO saved = fileService.createNewFile(dto, admin.getId(), FileService.PRIVATE);

        List<FolderWebhookService.ResponseView> failedList = awaitCompleted(saved.getFileInfoId(), 1);
        assertThat(failedList).hasSize(1);
        assertThat(failedList.getFirst().status()).isEqualTo("FAILED");
        assertThat(failedList.getFirst().httpStatus()).isEqualTo(500);
        assertThat(failedList.getFirst().errorMessage()).contains("HTTP 500");

        // Now receiver recovers -> click Retry!
        responseStatus.set(200);
        responseBody = "{\"recovered\":true,\"ticket\":\"T-99\"}";

        int responseId = failedList.getFirst().id();
        mockMvc.perform(post("/settings/folder-webhooks/files/{fid}/responses/{rid}/retry",
                        saved.getFileInfoId(), responseId)
                        .with(user(principalOf(admin, PermissionEnum.ADMIN)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection());

        List<FolderWebhookService.ResponseView> retried = awaitStatus(saved.getFileInfoId(), "SUCCESS");
        assertThat(retried.getFirst().status()).isEqualTo("SUCCESS");
        assertThat(retried.getFirst().httpStatus()).isEqualTo(200);
        assertThat(retried.getFirst().responseJson()).contains("\"recovered\" : true");
    }

    @Test
    @DisplayName("RBAC denies unauthorized users from folder webhook administration and export")
    void rbacEnforced() throws Exception {
        mockMvc.perform(get("/settings/folder-webhooks")
                        .with(user(principalOf(unprivileged))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/settings/folder-webhooks")
                        .with(user(principalOf(unprivileged, PermissionEnum.WEBHOOKS_PAGE)))
                        .with(csrf())
                        .param("name", "No Perm")
                        .param("folderId", String.valueOf(watchedFolder.getId()))
                        .param("url", receiverUrl))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/settings/folder-webhooks/export.xlsx")
                        .with(user(principalOf(admin, PermissionEnum.WEBHOOKS_PAGE))))
                .andExpect(status().isOk());
    }

    private List<FolderWebhookService.ResponseView> awaitCompleted(int fileInfoId, int expectedCount) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            List<FolderWebhookService.ResponseView> list = folderWebhookService.listResponsesForFile(fileInfoId);
            if (list.size() >= expectedCount && list.stream().noneMatch(r -> "PENDING".equals(r.status()))) {
                return list;
            }
            Thread.sleep(50);
        }
        return folderWebhookService.listResponsesForFile(fileInfoId);
    }

    private List<FolderWebhookService.ResponseView> awaitStatus(int fileInfoId, String expectedStatus) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            List<FolderWebhookService.ResponseView> list = folderWebhookService.listResponsesForFile(fileInfoId);
            if (!list.isEmpty() && expectedStatus.equals(list.getFirst().status())) {
                return list;
            }
            Thread.sleep(50);
        }
        return folderWebhookService.listResponsesForFile(fileInfoId);
    }

    private static UserDetailsImpl principalOf(User u, PermissionEnum... perms) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(u.getId());
        principal.setUsername(u.getUsername());
        principal.setPassword("irrelevant");
        principal.setEnabled(u.getEnabled());
        principal.setState(0);
        principal.setLoginType(u.getLoginType());
        principal.setPermissions(List.of(perms));
        return principal;
    }

    @Test
    @DisplayName("what a receiver said as it failed is for who looks after the rules; a file's reader learns that it failed (issue 162)")
    void aFailureIsNotToldToEveryReader() {
        FolderWebhookService.ResponseView failed = new FolderWebhookService.ResponseView(1, "e", 2, "rule", 3, 4, "a.txt", 1, "FAILED", 500,
                "{\"trace\":\"inner\"}", "HTTP 500: inner", "u", null, null, java.time.Instant.now());
        assertThat(failed.withoutError().responseJson()).isNull();
        assertThat(failed.withoutError().errorMessage()).isNull();
        assertThat(failed.withoutError().httpStatus()).isEqualTo(500);
    }
}

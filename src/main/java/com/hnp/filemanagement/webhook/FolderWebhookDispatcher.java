package com.hnp.filemanagement.webhook;

import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.storage.BlobStore;
import com.hnp.filemanagement.storage.StorageKey;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Asynchronous multipart/form-data file dispatcher for {@link FolderWebhookRule}s (roadmap 13.20).
 *
 * <p>Reads the stored bytes from {@link BlobStore} inside a short transaction, releases the
 * database connection, performs the HTTP POST with {@code Redirect.NEVER}, normalizes the
 * receiver's response into valid JSON, and persists the outcome in a second short transaction.
 */
@Component
public class FolderWebhookDispatcher {

    private static final Logger logger = LoggerFactory.getLogger(FolderWebhookDispatcher.class);
    private static final int MAX_RESPONSE_BYTES = 1_000_000;

    private final FileWebhookResponseRepository responseRepository;
    private final BlobStore blobStore;
    private final WebhookProperties webhookProperties;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final JsonMapper jsonMapper;
    private final HttpClient httpClient;
    private final ExecutorService executor;

    public FolderWebhookDispatcher(FileWebhookResponseRepository responseRepository,
                                   BlobStore blobStore,
                                   WebhookProperties webhookProperties,
                                   PlatformTransactionManager transactionManager,
                                   Clock clock) {
        this.responseRepository = responseRepository;
        this.blobStore = blobStore;
        this.webhookProperties = webhookProperties;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.jsonMapper = JsonMapper.builder().build();
        this.httpClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        AtomicInteger seq = new AtomicInteger(1);
        this.executor = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "folder-webhook-sender-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }

    /** Schedules asynchronous dispatch of a {@link FileWebhookResponse} row. */
    public void dispatchAsync(int responseId) {
        executor.submit(() -> {
            try {
                dispatchNow(responseId);
            } catch (Exception e) {
                logger.warn("Unexpected error dispatching folder webhook response id={}: {}", responseId, e.getMessage());
            }
        });
    }

    /** Executes one dispatch synchronously (used by worker threads and deterministic tests). */
    public void dispatchNow(int responseId) {
        DispatchJob job = tx.execute(status -> loadJob(responseId));
        if (job == null) {
            return;
        }

        Instant sentAt = Instant.now(clock);
        URI uri;
        try {
            uri = URI.create(job.url());
        } catch (IllegalArgumentException e) {
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    "Invalid webhook URL: " + e.getMessage(), sentAt);
            return;
        }

        if (!isUrlPermitted(uri, webhookProperties.allowedHosts())) {
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    "Webhook target URL is not permitted by host policy", sentAt);
            return;
        }

        byte[] fileBytes;
        try {
            Resource resource = blobStore.open(StorageKey.of(job.storageKey()));
            try (InputStream in = resource.getInputStream()) {
                fileBytes = in.readAllBytes();
            }
        } catch (Exception e) {
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    "Could not read stored file bytes: " + truncate(e.getMessage(), 900), sentAt);
            return;
        }

        String boundary = "----FMWebhookBoundary" + UUID.randomUUID().toString().replace("-", "");
        byte[] multipartBody;
        try {
            multipartBody = buildMultipartBody(boundary, job, fileBytes);
        } catch (IOException e) {
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    "Could not build multipart request: " + truncate(e.getMessage(), 900), sentAt);
            return;
        }

        int timeout = Math.clamp(job.timeoutSeconds(), 5, 120);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(timeout))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("Accept", "application/json, */*;q=0.8")
                .header("X-FM-Delivery-Id", job.responseExternalId())
                .header("X-FM-Rule-Id", String.valueOf(job.ruleId()))
                .header("X-FM-File-Id", String.valueOf(job.fileInfoId()))
                .header("X-FM-Revision-Id", String.valueOf(job.fileDetailsId()))
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipartBody));

        if (job.authHeaderName() != null && !job.authHeaderName().isBlank()
                && job.authHeaderValue() != null && !job.authHeaderValue().isBlank()) {
            reqBuilder.header(job.authHeaderName().strip(), job.authHeaderValue().strip());
        }
        if (job.signingSecret() != null && !job.signingSecret().isBlank()) {
            String timestamp = String.valueOf(sentAt.getEpochSecond());
            String sig = hmacSha256Hex(job.signingSecret(), timestamp + "." + job.fileChecksumOrEmpty());
            reqBuilder.header("X-FM-Timestamp", timestamp);
            reqBuilder.header("X-FM-Signature", "sha256=" + sig);
        }

        try {
            HttpResponse<byte[]> resp = httpClient.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofByteArray());
            int code = resp.statusCode();
            byte[] rawBytes = resp.body() == null ? new byte[0] : resp.body();
            String rawText = rawBytes.length > MAX_RESPONSE_BYTES
                    ? new String(rawBytes, 0, MAX_RESPONSE_BYTES, StandardCharsets.UTF_8)
                    : new String(rawBytes, StandardCharsets.UTF_8);

            if (code >= 200 && code < 300) {
                String normalizedJson = normalizeJsonResponse(rawText, code);
                saveOutcome(responseId, FileWebhookResponseStatus.SUCCESS, code, normalizedJson, null, sentAt);
            } else {
                String jsonErrorBody = tryPrettyJson(rawText);
                String errMsg = "HTTP " + code + (rawText.isBlank() ? "" : ": " + truncate(rawText.strip(), 800));
                saveOutcome(responseId, FileWebhookResponseStatus.FAILED, code, jsonErrorBody, errMsg, sentAt);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    "Webhook dispatch interrupted", sentAt);
        } catch (Exception e) {
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    truncate(e.getClass().getSimpleName() + ": " + e.getMessage(), 950), sentAt);
        }
    }

    static boolean isUrlPermitted(URI uri, java.util.List<String> allowedHosts) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null || uri.getRawUserInfo() != null) {
            return false;
        }
        String scheme = uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return false;
        }
        if (allowedHosts != null && !allowedHosts.isEmpty()) {
            return WebhookHosts.allowed(uri, allowedHosts);
        }
        return true;
    }

    private DispatchJob loadJob(int responseId) {
        FileWebhookResponse resp = responseRepository.findByIdForDispatch(responseId).orElse(null);
        if (resp == null) {
            return null;
        }
        FolderWebhookRule rule = resp.getRule();
        FileInfo fi = resp.getFileInfo();
        FileDetails fd = resp.getFileDetails();
        Folder folder = fi.getFolder();
        return new DispatchJob(
                resp.getId(),
                resp.getExternalId(),
                rule.getId(),
                rule.getName(),
                rule.getUrl(),
                rule.getSigningSecret(),
                rule.getAuthHeaderName(),
                rule.getAuthHeaderValue(),
                rule.getTimeoutSeconds(),
                fi.getId(),
                fi.getExternalId(),
                fd.getId(),
                fd.getExternalId(),
                fd.getFileName(),
                fd.getContentType(),
                fd.getStorageKey(),
                fd.getVersion() == null ? 1 : fd.getVersion(),
                fd.getChecksumSha256() == null ? "" : fd.getChecksumSha256(),
                folder.getId(),
                folder.getDisplayName(),
                folder.getKeyPath() == null ? "" : folder.getKeyPath(),
                resp.getRequestedBy().getUsername()
        );
    }

    private void saveOutcome(int responseId, FileWebhookResponseStatus status, Integer httpStatus,
                             String responseJson, String errorMessage, Instant sentAt) {
        tx.executeWithoutResult(txStatus -> responseRepository.findById(responseId).ifPresent(row -> {
            row.setStatus(status);
            row.setHttpStatus(httpStatus);
            row.setResponseJson(responseJson);
            row.setErrorMessage(errorMessage == null ? null : truncate(errorMessage, 1000));
            row.setSentAt(sentAt);
            row.setCompletedAt(Instant.now(clock));
        }));
    }

    private byte[] buildMultipartBody(String boundary, DispatchJob job, byte[] fileBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(fileBytes.length + 2048);
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("fileInfoId", String.valueOf(job.fileInfoId()));
        fields.put("fileExternalId", job.fileExternalId());
        fields.put("fileDetailsId", String.valueOf(job.fileDetailsId()));
        fields.put("revisionExternalId", job.revisionExternalId());
        fields.put("fileName", job.fileName());
        fields.put("version", String.valueOf(job.version()));
        fields.put("folderId", String.valueOf(job.folderId()));
        fields.put("folderName", job.folderName());
        fields.put("folderPath", job.folderKeyPath());
        fields.put("ruleId", String.valueOf(job.ruleId()));
        fields.put("ruleName", job.ruleName());
        fields.put("uploadedBy", job.uploadedByUsername());
        fields.put("checksumSha256", job.fileChecksumOrEmpty());

        for (Map.Entry<String, String> entry : fields.entrySet()) {
            out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(("Content-Disposition: form-data; name=\"" + entry.getKey() + "\"\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.write((entry.getValue() == null ? "" : entry.getValue()).getBytes(StandardCharsets.UTF_8));
            out.write("\r\n".getBytes(StandardCharsets.UTF_8));
        }

        String safeFileName = job.fileName().replace("\"", "_").replace("\r", "").replace("\n", "");
        String contentType = (job.contentType() == null || job.contentType().isBlank())
                ? "application/octet-stream" : job.contentType();

        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + safeFileName + "\"\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(fileBytes);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    private String normalizeJsonResponse(String rawText, int httpStatus) {
        if (rawText == null || rawText.isBlank()) {
            ObjectNode node = jsonMapper.createObjectNode();
            node.put("ok", true);
            node.put("httpStatus", httpStatus);
            return jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node);
        }
        String pretty = tryPrettyJson(rawText);
        if (pretty != null) {
            return pretty;
        }
        ObjectNode wrapped = jsonMapper.createObjectNode();
        wrapped.put("httpStatus", httpStatus);
        wrapped.put("body", rawText.strip());
        return jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(wrapped);
    }

    private String tryPrettyJson(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        try {
            JsonNode tree = jsonMapper.readTree(rawText);
            return jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(tree);
        } catch (Exception e) {
            return null;
        }
    }

    private static String hmacSha256Hex(String secret, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 failed", e);
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private record DispatchJob(int responseId, String responseExternalId,
                               int ruleId, String ruleName, String url,
                               String signingSecret, String authHeaderName, String authHeaderValue,
                               int timeoutSeconds,
                               int fileInfoId, String fileExternalId,
                               int fileDetailsId, String revisionExternalId,
                               String fileName, String contentType, String storageKey,
                               int version, String fileChecksumOrEmpty,
                               int folderId, String folderName, String folderKeyPath,
                               String uploadedByUsername) {
    }
}

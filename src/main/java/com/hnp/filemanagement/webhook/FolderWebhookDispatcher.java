package com.hnp.filemanagement.webhook;

import java.util.List;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.storage.BlobStore;
import com.hnp.filemanagement.storage.StorageKey;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
import java.io.UncheckedIOException;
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
    private static final Duration RESUME_WINDOW = Duration.ofDays(1);

    private final FileWebhookResponseRepository responseRepository;
    private final BlobStore blobStore;
    private final WebhookProperties webhookProperties;
    private final WebhookSecrets secrets;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final JsonMapper jsonMapper;
    private final HttpClient httpClient;
    private final ExecutorService executor;

    public FolderWebhookDispatcher(FileWebhookResponseRepository responseRepository,
                                   BlobStore blobStore,
                                   WebhookProperties webhookProperties,
                                   WebhookSecrets secrets,
                                   PlatformTransactionManager transactionManager,
                                   Clock clock) {
        this.responseRepository = responseRepository;
        this.blobStore = blobStore;
        this.webhookProperties = webhookProperties;
        this.secrets = secrets;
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

    /**
     * Picks up what a stopped process left waiting: the queue is this process's memory, the rows are not. A row of
     * the last day is sent now - at least once, so a receiver tells a repeat by {@code X-FM-Delivery-Id}; an older
     * one is marked failed, for a person to send again if it still matters.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void resumePending() {
        try {
            Instant since = Instant.now(clock).minus(RESUME_WINDOW);
            Integer abandoned = tx.execute(status -> responseRepository.abandonPendingBefore(since, Instant.now(clock)));
            List<Integer> waiting = responseRepository.findPendingIds();
            if (!waiting.isEmpty() || (abandoned != null && abandoned > 0)) {
                logger.info("folder webhooks left by the last process: {} sent now, {} given up", waiting.size(), abandoned);
            }
            waiting.forEach(this::dispatchAsync);
        } catch (RuntimeException e) {
            logger.error("folder webhooks left waiting could not be resumed", e);
        }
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
                    "Invalid webhook URL", sentAt);
            return;
        }

        if (!WebhookHosts.maySend(uri, webhookProperties.allowedHosts())) {
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    "Webhook target URL is not permitted by host policy", sentAt);
            return;
        }

        try {
            send(job, uri, sentAt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    "Webhook dispatch interrupted", sentAt);
        } catch (Exception e) {
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, null, null,
                    truncate(e.getClass().getSimpleName() + ": " + e.getMessage(), 950), sentAt);
        }
    }

    private void send(DispatchJob job, URI uri, Instant sentAt) throws IOException, InterruptedException {
        int responseId = job.responseId();
        String boundary = "----FMWebhookBoundary" + UUID.randomUUID().toString().replace("-", "");
        var multipartBody = buildMultipartBody(boundary, job);
        int timeout = Math.clamp(job.timeoutSeconds(), 5, 120);
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(timeout))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("Accept", "application/json, */*;q=0.8")
                .header("X-FM-Delivery-Id", job.responseExternalId())
                .header("X-FM-Rule-Id", String.valueOf(job.ruleId()))
                .header("X-FM-File-Id", String.valueOf(job.fileInfoId()))
                .header("X-FM-Revision-Id", String.valueOf(job.fileDetailsId()))
                .POST(multipartBody);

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

        HttpResponse<byte[]> resp = httpClient.send(reqBuilder.build(),
                HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), MAX_RESPONSE_BYTES));
        int code = resp.statusCode();
        String rawText = new String(resp.body(), StandardCharsets.UTF_8);
        if (code >= 200 && code < 300) {
            String normalizedJson = normalizeJsonResponse(rawText, code);
            saveOutcome(responseId, FileWebhookResponseStatus.SUCCESS, code, normalizedJson, null, sentAt);
        } else {
            String jsonErrorBody = tryPrettyJson(rawText);
            String errMsg = "HTTP " + code + (rawText.isBlank() ? "" : ": " + truncate(rawText.strip(), 800));
            saveOutcome(responseId, FileWebhookResponseStatus.FAILED, code, jsonErrorBody, errMsg, sentAt);
        }
    }

    static boolean isUrlPermitted(URI uri, java.util.List<String> allowedHosts) {
        return uri != null && allowedHosts != null && WebhookHosts.allowed(uri, allowedHosts);
    }

    private DispatchJob loadJob(int responseId) {
        FileWebhookResponse resp = responseRepository.findByIdForDispatch(responseId).orElse(null);
        if (resp == null || resp.getStatus() != FileWebhookResponseStatus.PENDING) {
            return null;
        }
        FolderWebhookRule rule = resp.getRule();
        FileInfo fi = resp.getFileInfo();
        FileDetails fd = resp.getFileDetails();
        Folder folder = fi.getFolder();
        if (!rule.covers(folder) || !fd.getFileInfo().getId().equals(fi.getId())) {
            resp.setStatus(FileWebhookResponseStatus.FAILED);
            resp.setErrorMessage("Rule disabled or file outside subscribed folder");
            resp.setCompletedAt(Instant.now(clock));
            return null;
        }
        String signingSecret;
        String authHeaderValue;
        try {
            signingSecret = secrets.openFolderSigning(rule.getId(), rule.getSigningSecret());
            authHeaderValue = secrets.openFolderAuth(rule.getId(), rule.getAuthHeaderValue());
        } catch (IllegalStateException e) {
            // The master key is gone or another: never sent unsigned, and never left waiting for ever.
            logger.warn("the secrets of folder webhook rule id={} cannot be opened with this master key", rule.getId());
            resp.setStatus(FileWebhookResponseStatus.FAILED);
            resp.setErrorMessage("The rule's secrets cannot be opened with the configured master key");
            resp.setCompletedAt(Instant.now(clock));
            return null;
        }
        return new DispatchJob(
                resp.getId(),
                resp.getExternalId(),
                rule.getId(),
                rule.getName(),
                rule.getUrl(),
                signingSecret,
                rule.getAuthHeaderName(),
                authHeaderValue,
                rule.getTimeoutSeconds(),
                fi.getId(),
                fi.getExternalId(),
                fd.getId(),
                fd.getExternalId(),
                fd.getFileName(),
                fd.getContentType(),
                fd.getStorageKey(),
                fd.getFileSize(),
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

    private HttpRequest.BodyPublisher buildMultipartBody(String boundary, DispatchJob job) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(2048);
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
        var body = HttpRequest.BodyPublishers.ofInputStream(() -> {
            try {
                return blobStore.open(StorageKey.of(job.storageKey())).getInputStream();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        return HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()),
                job.size() > 0 ? HttpRequest.BodyPublishers.fromPublisher(body, job.size()) : body,
                HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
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
                               String fileName, String contentType, String storageKey, long size,
                               int version, String fileChecksumOrEmpty,
                               int folderId, String folderName, String folderKeyPath,
                               String uploadedByUsername) {
    }
}

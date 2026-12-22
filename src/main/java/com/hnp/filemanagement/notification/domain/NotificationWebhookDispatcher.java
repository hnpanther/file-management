package com.hnp.filemanagement.notification.domain;

import com.hnp.filemanagement.webhook.WebhookHosts;
import com.hnp.filemanagement.webhook.WebhookProperties;
import com.hnp.filemanagement.webhook.WebhookSecrets;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Asynchronous per-user notification webhook dispatcher.
 *
 * <p>Delivers a signed JSON HTTP POST to a user's configured webhook URL whenever a new notification
 * is persisted and committed. Failures are logged and never impact the calling transaction.
 */
@Component
public class NotificationWebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(NotificationWebhookDispatcher.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    /** How many may wait: a receiver that hangs must not fill the memory. What is dropped is still in the inbox. */
    private static final int QUEUE = 1000;

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUE), r -> {
        Thread t = new Thread(r, "user-notification-webhook");
        t.setDaemon(true);
        return t;
    });

    private final WebhookProperties properties;
    private final WebhookSecrets secrets;

    public NotificationWebhookDispatcher(WebhookProperties properties, WebhookSecrets secrets) {
        this.properties = properties;
        this.secrets = secrets;
    }

    /** Where one person's notifications go, the secret as it is stored. Prints neither: an address may carry a token. */
    public record Target(int preferenceId, int userId, String url, String storedSecret) {
        @Override
        public String toString() {
            return "Target[userId=" + userId + "]";
        }
    }

    public void dispatchAsync(Target target, NotificationDTO notification) {
        if (target.url() == null || target.url().isBlank() || notification == null) {
            return;
        }
        try {
            executor.execute(() -> sendNow(target, notification));
        } catch (RejectedExecutionException e) {
            log.warn("notification webhook dropped, too many are waiting: recipientUserId={}", target.userId());
        }
    }

    void sendNow(Target target, NotificationDTO notification) {
        int recipientUserId = target.userId();
        try {
            URI uri = URI.create(target.url().trim());
            // Asked again at every send: a host taken off the list is called no more, whatever was saved.
            if (!WebhookHosts.allowed(uri, properties.allowedHosts())) {
                log.warn("notification webhook not sent, its host is not allowed: recipientUserId={}", recipientUserId);
                return;
            }
            String webhookSecret = secrets.openNotification(target.preferenceId(), target.storedSecret());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("event", "USER_NOTIFICATION");
            payload.put("notificationId", notification.externalId());
            payload.put("recipientUserId", recipientUserId);
            payload.put("kind", notification.kind() != null ? notification.kind().name() : "");
            payload.put("title", notification.title());
            payload.put("body", notification.body());
            payload.put("subjectType", notification.subjectType());
            payload.put("subjectId", notification.subjectId());
            payload.put("linkUrl", notification.linkUrl());
            payload.put("createdAt", notification.createdAt() != null ? notification.createdAt().toString() : null);

            String json = JSON.writeValueAsString(payload);
            HttpRequest.Builder req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("X-Notification-Event", "USER_NOTIFICATION")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            if (webhookSecret != null && !webhookSecret.isBlank()) {
                req.header("X-Notification-Signature", "sha256=" + hmacSha256Hex(webhookSecret, json));
            }
            HttpResponse<Void> resp = httpClient.send(req.build(), HttpResponse.BodyHandlers.discarding());
            if (resp.statusCode() >= 400) {
                log.warn("user notification webhook returned HTTP {} for recipientUserId={}", resp.statusCode(), recipientUserId);
            }
        } catch (Exception e) {
            // Never its message: it may quote the address, and an address may carry a token.
            log.warn("user notification webhook delivery failed for recipientUserId={}: {}", recipientUserId,
                    e.getClass().getSimpleName());
        }
    }

    private static String hmacSha256Hex(String secret, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}

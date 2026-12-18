package com.hnp.filemanagement.notification.domain;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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

    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "user-notification-webhook");
        t.setDaemon(true);
        return t;
    });

    public void dispatchAsync(String webhookUrl, String webhookSecret, NotificationDTO notification, int recipientUserId) {
        if (webhookUrl == null || webhookUrl.isBlank() || notification == null) {
            return;
        }
        executor.submit(() -> sendNow(webhookUrl, webhookSecret, notification, recipientUserId));
    }

    void sendNow(String webhookUrl, String webhookSecret, NotificationDTO notification, int recipientUserId) {
        try {
            URI uri = URI.create(webhookUrl.trim());
            String scheme = uri.getScheme();
            if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
                log.warn("skipping user notification webhook with unsupported scheme: {}", scheme);
                return;
            }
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
            log.warn("user notification webhook delivery failed for recipientUserId={}: {}", recipientUserId, e.getMessage());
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

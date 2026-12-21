package com.hnp.filemanagement.notification.domain;

import com.hnp.filemanagement.notification.persistence.NotificationRepository;
import com.hnp.filemanagement.notification.persistence.UserNotificationPreferenceRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Shared in-app notification inbox service (roadmap 13.3 + 8.15) with optional per-user webhook
 * notification delivery.
 *
 * <p>Notifications are written inside the originating business transaction so a rolled-back action
 * never leaves a phantom alert. When the recipient has enabled their personal notification webhook,
 * delivery is dispatched asynchronously after the database transaction commits.
 */
@Service
@Transactional(readOnly = true)
public class NotificationService {

    public record PreferenceDTO(boolean webhookEnabled, String webhookUrl, boolean hasSecret, Instant updatedAt) {}

    private final NotificationRepository repository;
    private final UserNotificationPreferenceRepository preferenceRepository;
    private final NotificationWebhookDispatcher webhookDispatcher;
    private final Clock clock;

    public NotificationService(NotificationRepository repository,
                               UserNotificationPreferenceRepository preferenceRepository,
                               NotificationWebhookDispatcher webhookDispatcher,
                               Clock clock) {
        this.repository = repository;
        this.preferenceRepository = preferenceRepository;
        this.webhookDispatcher = webhookDispatcher;
        this.clock = clock;
    }

    @Transactional
    public NotificationDTO notifyUser(int recipientUserId, NotificationKind kind, String title, String body,
                                      String subjectType, Integer subjectId, String linkUrl, String dedupeKey) {
        if (dedupeKey != null && !dedupeKey.isBlank() && repository.existsByDedupeKey(dedupeKey)) {
            return null;
        }
        Notification n = new Notification();
        n.setExternalId(UUID.randomUUID().toString());
        n.setRecipientUserId(recipientUserId);
        n.setKind(kind);
        n.setTitle(truncate(title, 250));
        n.setBody(truncate(body, 1000));
        n.setSubjectType(subjectType);
        n.setSubjectId(subjectId);
        n.setLinkUrl(truncate(linkUrl, 500));
        n.setDedupeKey(dedupeKey != null && !dedupeKey.isBlank() ? truncate(dedupeKey, 200) : null);
        n.setRead(false);
        n.setCreatedAt(Instant.now(clock));
        repository.save(n);
        NotificationDTO dto = NotificationDTO.from(n);

        preferenceRepository.findByUserId(recipientUserId).ifPresent(pref -> {
            if (pref.isWebhookEnabled() && pref.getWebhookUrl() != null && !pref.getWebhookUrl().isBlank()) {
                String url = pref.getWebhookUrl();
                String secret = pref.getWebhookSecret();
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            webhookDispatcher.dispatchAsync(url, secret, dto, recipientUserId);
                        }
                    });
                } else {
                    webhookDispatcher.dispatchAsync(url, secret, dto, recipientUserId);
                }
            }
        });
        return dto;
    }

    public PreferenceDTO getPreference(int userId) {
        return preferenceRepository.findByUserId(userId)
                .map(p -> new PreferenceDTO(p.isWebhookEnabled(), p.getWebhookUrl(),
                        p.getWebhookSecret() != null && !p.getWebhookSecret().isBlank(), p.getUpdatedAt()))
                .orElse(new PreferenceDTO(false, "", false, null));
    }

    @Transactional
    public PreferenceDTO savePreference(int userId, boolean webhookEnabled, String webhookUrl, String webhookSecret) {
        String cleanUrl = webhookUrl == null ? "" : webhookUrl.trim();
        if (webhookEnabled) {
            if (cleanUrl.isEmpty()) {
                throw new InvalidDataException("webhook URL is required when webhook notification is enabled",
                        "notifications.webhook.error.urlRequired");
            }
            try {
                URI uri = URI.create(cleanUrl);
                String scheme = uri.getScheme();
                if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                        || uri.getHost() == null || uri.getHost().isBlank()) {
                    throw new InvalidDataException("webhook URL must be a valid http:// or https:// address",
                            "notifications.webhook.error.invalidUrl");
                }
            } catch (IllegalArgumentException e) {
                throw new InvalidDataException("webhook URL is not valid", "notifications.webhook.error.invalidUrl");
            }
        }
        UserNotificationPreference pref = preferenceRepository.findByUserId(userId).orElseGet(() -> {
            UserNotificationPreference created = new UserNotificationPreference();
            created.setUserId(userId);
            return created;
        });
        pref.setWebhookEnabled(webhookEnabled);
        pref.setWebhookUrl(cleanUrl.isEmpty() ? null : truncate(cleanUrl, 500));
        if (webhookSecret != null && !webhookSecret.isBlank()) {
            pref.setWebhookSecret(truncate(webhookSecret.trim(), 200));
        }
        pref.setUpdatedAt(Instant.now(clock));
        preferenceRepository.save(pref);
        return new PreferenceDTO(pref.isWebhookEnabled(), pref.getWebhookUrl(),
                pref.getWebhookSecret() != null && !pref.getWebhookSecret().isBlank(), pref.getUpdatedAt());
    }

    public long unreadCount(int userId) {
        return repository.countByRecipientUserIdAndReadFalse(userId);
    }

    public List<NotificationDTO> listForUser(int userId, boolean unreadOnly, int limit) {
        int bounded = Math.max(1, Math.min(limit, 200));
        List<Notification> rows = unreadOnly
                ? repository.findUnreadForUser(userId, PageRequest.of(0, bounded))
                : repository.findRecentForUser(userId, PageRequest.of(0, bounded));
        return rows.stream().map(NotificationDTO::from).toList();
    }

    @Transactional
    public String markRead(String externalId, int userId) {
        Notification n = repository.findByExternalIdAndRecipientUserId(externalId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("notification not found"));
        if (!n.isRead()) {
            n.setRead(true);
            n.setReadAt(Instant.now(clock));
        }
        return n.getLinkUrl();
    }

    @Transactional
    public void markTaskRead(int userId, int taskId) {
        repository.markTaskRead(userId, "task-assigned:" + taskId + ":" + userId, Instant.now(clock));
    }

    /** Retain the notification history but retire links to actions which can no longer be taken. */
    @Transactional
    public void retireRequests(java.util.Collection<String> keys) {
        if (!keys.isEmpty()) retire(repository.findByDedupeKeyIn(keys));
    }

    @Transactional
    public void retirePooledRequests(String subjectType, int subjectId, NotificationKind kind,
                                     java.util.Collection<Integer> recipients) {
        if (!recipients.isEmpty()) retire(repository.pooledRequests(subjectType, subjectId, kind, recipients));
    }

    private void retire(List<Notification> notifications) {
        Instant now = Instant.now(clock);
        for (var notification : notifications) {
            if (!notification.isRead()) {
                notification.setRead(true);
                notification.setReadAt(now);
            }
            notification.setLinkUrl(null);
        }
    }

    @Transactional
    public int markLinkRead(int userId, String link) {
        return repository.markLinkRead(userId, link, Instant.now(clock));
    }

    @Transactional
    public int markAllRead(int userId) {
        return repository.markAllRead(userId, Instant.now(clock));
    }

    @Transactional
    public int purgeOldRead(int retentionDays) {
        if (retentionDays <= 0) {
            return 0;
        }
        Instant cutoff = Instant.now(clock).minus(Duration.ofDays(retentionDays));
        return repository.deleteReadOlderThan(cutoff);
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}

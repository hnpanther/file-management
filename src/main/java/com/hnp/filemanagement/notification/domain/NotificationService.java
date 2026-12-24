package com.hnp.filemanagement.notification.domain;

import com.hnp.filemanagement.webhook.WebhookHosts;
import com.hnp.filemanagement.webhook.WebhookProperties;
import com.hnp.filemanagement.webhook.WebhookSecrets;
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
    private final WebhookProperties webhookProperties;
    private final WebhookSecrets webhookSecrets;
    private final Clock clock;

    public NotificationService(NotificationRepository repository,
                               UserNotificationPreferenceRepository preferenceRepository,
                               NotificationWebhookDispatcher webhookDispatcher,
                               WebhookProperties webhookProperties,
                               WebhookSecrets webhookSecrets,
                               Clock clock) {
        this.repository = repository;
        this.preferenceRepository = preferenceRepository;
        this.webhookDispatcher = webhookDispatcher;
        this.webhookProperties = webhookProperties;
        this.webhookSecrets = webhookSecrets;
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
                var target = new NotificationWebhookDispatcher.Target(pref.getId(), recipientUserId,
                        pref.getWebhookUrl(), pref.getWebhookSecret());
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            webhookDispatcher.dispatchAsync(target, dto);
                        }
                    });
                } else {
                    webhookDispatcher.dispatchAsync(target, dto);
                }
            }
        });
        return dto;
    }

    /**
     * Tells many people the same thing - whoever holds a role, everybody in a unit - in one statement. Whoever has a
     * webhook of their own switched on is told through {@link #notifyUser}, one by one, as for any other notification.
     *
     * @param body never empty: what the notification says beyond its title
     */
    @Transactional
    public void notifyEach(List<Integer> recipients, NotificationKind kind, String title, String body, String subjectType,
                           int subjectId, String linkUrl) {
        if (recipients.isEmpty()) {
            return;
        }
        var withWebhook = new java.util.HashSet<>(preferenceRepository.findUserIdsWithWebhook());
        recipients.stream().filter(withWebhook::contains)
                .forEach(id -> notifyUser(id, kind, title, body, subjectType, subjectId, linkUrl, null));
        Integer[] others = recipients.stream().filter(id -> !withWebhook.contains(id)).toArray(Integer[]::new);
        if (others.length > 0) {
            repository.insertForEach(others, kind.name(), truncate(title, 250), truncate(body, 1000), subjectType, subjectId,
                    truncate(linkUrl, 500), Instant.now(clock));
        }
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
                // Anybody has this page: without the list the server would call any address inside the network for them.
                if (!WebhookHosts.allowed(uri, webhookProperties.allowedHosts())) {
                    throw new InvalidDataException("webhook host is not allowed", "notifications.webhook.error.hostNotAllowed");
                }
            } catch (IllegalArgumentException e) {
                throw new InvalidDataException("webhook URL is not valid", "notifications.webhook.error.invalidUrl");
            }
        }
        if (cleanUrl.length() > 500) {
            throw new InvalidDataException("webhook URL is too long", "notifications.webhook.error.invalidUrl");
        }
        String secret = webhookSecret == null || webhookSecret.isBlank() ? null : webhookSecret.trim();
        if (secret != null && secret.length() > 200) {
            throw new InvalidDataException("secret too long", "webhook.invalid.secretTooLong", 200);
        }
        if (secret != null && !webhookSecrets.configured()) {
            throw new InvalidDataException("no master key", "webhook.invalid.noMasterKey");
        }
        UserNotificationPreference pref = preferenceRepository.findByUserId(userId).orElseGet(() -> {
            UserNotificationPreference created = new UserNotificationPreference();
            created.setUserId(userId);
            return created;
        });
        pref.setWebhookEnabled(webhookEnabled);
        pref.setWebhookUrl(cleanUrl.isEmpty() ? null : cleanUrl);
        pref.setUpdatedAt(Instant.now(clock));
        preferenceRepository.save(pref);
        if (secret != null) {
            pref.setWebhookSecret(webhookSecrets.sealNotification(pref.getId(), secret));
        }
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

    /** One request told to several people, each under its key and their id: whoever answers it, it closes for all. */
    @Transactional
    public void retireRequestsStartingWith(String subjectType, int subjectId, NotificationKind kind, String keyPrefix) {
        retire(repository.findBySubjectTypeAndSubjectIdAndKindAndDedupeKeyStartingWith(subjectType, subjectId, kind, keyPrefix));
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

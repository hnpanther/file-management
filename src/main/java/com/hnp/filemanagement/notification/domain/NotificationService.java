package com.hnp.filemanagement.notification.domain;

import com.hnp.filemanagement.notification.persistence.NotificationRepository;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Shared in-app notification inbox service (roadmap 13.3 + 8.15).
 *
 * <p>Notifications are written inside the originating business transaction so a rolled-back action
 * never leaves a phantom alert. An optional {@code dedupeKey} guarantees idempotency across retries
 * and scheduled reminders.
 */
@Service
@Transactional(readOnly = true)
public class NotificationService {

    private final NotificationRepository repository;
    private final Clock clock;

    public NotificationService(NotificationRepository repository, Clock clock) {
        this.repository = repository;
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
        return NotificationDTO.from(n);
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
    public void markRead(String externalId, int userId) {
        Notification n = repository.findByExternalIdAndRecipientUserId(externalId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("notification not found"));
        if (!n.isRead()) {
            n.setRead(true);
            n.setReadAt(Instant.now(clock));
        }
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

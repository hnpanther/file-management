package com.hnp.filemanagement.notification.persistence;

import com.hnp.filemanagement.notification.domain.Notification;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface NotificationRepository extends JpaRepository<Notification, Integer> {

    boolean existsByDedupeKey(String dedupeKey);

    List<Notification> findByDedupeKeyIn(java.util.Collection<String> keys);

    List<Notification> findBySubjectTypeAndSubjectIdAndKindAndDedupeKeyStartingWith(String subjectType, int subjectId,
            com.hnp.filemanagement.notification.domain.NotificationKind kind, String keyPrefix);

    @Query("""
            select n from Notification n where n.subjectType = :subjectType and n.subjectId = :subjectId
              and n.kind = :kind and n.dedupeKey is null and n.linkUrl is not null
              and n.recipientUserId in :recipients
            """)
    List<Notification> pooledRequests(String subjectType, int subjectId,
            com.hnp.filemanagement.notification.domain.NotificationKind kind, java.util.Collection<Integer> recipients);

    Optional<Notification> findByExternalIdAndRecipientUserId(String externalId, int recipientUserId);

    long countByRecipientUserIdAndReadFalse(int recipientUserId);

    @Query("""
            SELECT n FROM Notification n WHERE n.recipientUserId = :userId
              AND (n.linkUrl IS NOT NULL OR n.read = false
                OR n.kind <> com.hnp.filemanagement.notification.domain.NotificationKind.DOCUMENT_REVIEW_REQUESTED)
            ORDER BY n.createdAt DESC, n.id DESC
            """)
    List<Notification> findRecentForUser(@Param("userId") int userId, Pageable pageable);

    @Query("SELECT n FROM Notification n WHERE n.recipientUserId = :userId AND n.read = false ORDER BY n.createdAt DESC, n.id DESC")
    List<Notification> findUnreadForUser(@Param("userId") int userId, Pageable pageable);

    @Modifying
    @Query("UPDATE Notification n SET n.read = true, n.readAt = :now WHERE n.recipientUserId = :userId AND n.read = false")
    int markAllRead(@Param("userId") int userId, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE Notification n SET n.read = true, n.readAt = :now WHERE n.recipientUserId = :userId "
            + "AND n.read = false AND n.linkUrl = :link")
    int markLinkRead(@Param("userId") int userId, @Param("link") String link, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE Notification n SET n.read = true, n.readAt = :now WHERE n.recipientUserId = :userId "
            + "AND n.read = false AND n.dedupeKey = :key")
    int markTaskRead(@Param("userId") int userId, @Param("key") String key, @Param("now") Instant now);

    @Modifying
    @Query("DELETE FROM Notification n WHERE n.read = true AND n.createdAt < :before")
    int deleteReadOlderThan(@Param("before") Instant before);
}

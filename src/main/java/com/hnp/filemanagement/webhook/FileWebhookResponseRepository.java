package com.hnp.filemanagement.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * Persistence for stored webhook JSON responses per uploaded file revision (roadmap 13.20).
 */
public interface FileWebhookResponseRepository extends JpaRepository<FileWebhookResponse, Integer> {

    @Query("""
            SELECT r FROM FileWebhookResponse r
            JOIN FETCH r.rule rule
            JOIN FETCH r.fileDetails fd
            JOIN FETCH r.requestedBy
            WHERE r.fileInfo.id = :fileInfoId
            ORDER BY r.createdAt DESC, r.id DESC
            """)
    List<FileWebhookResponse> findByFileInfoIdWithDetails(@Param("fileInfoId") int fileInfoId);

    @Query("SELECT r.id FROM FileWebhookResponse r WHERE r.status = PENDING ORDER BY r.id")
    List<Integer> findPendingIds();

    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE FileWebhookResponse r SET r.status = FAILED, r.completedAt = :now,
                   r.errorMessage = 'Not sent before the application stopped'
            WHERE r.status = PENDING AND r.createdAt < :before
            """)
    int abandonPendingBefore(@Param("before") java.time.Instant before, @Param("now") java.time.Instant now);

    @Query("""
            SELECT r FROM FileWebhookResponse r
            JOIN FETCH r.rule rule
            JOIN FETCH rule.folder rf
            JOIN FETCH r.fileInfo fi
            JOIN FETCH fi.folder ff
            JOIN FETCH r.fileDetails fd
            JOIN FETCH r.requestedBy
            WHERE r.id = :id
            """)
    Optional<FileWebhookResponse> findByIdForDispatch(@Param("id") int id);
}

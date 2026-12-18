package com.hnp.filemanagement.webhook;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * Persistence for folder-to-webhook file push rules (roadmap 13.20).
 */
public interface FolderWebhookRuleRepository extends JpaRepository<FolderWebhookRule, Integer> {

    @Query("""
            SELECT r FROM FolderWebhookRule r
            JOIN FETCH r.folder f
            JOIN FETCH r.createdBy
            ORDER BY r.createdAt DESC, r.id DESC
            """)
    List<FolderWebhookRule> findAllWithFolderAndCreator();

    /**
     * Active rules that apply to a file uploaded into the folder with {@code folderId} and
     * materialized {@code folderPath}.
     */
    @Query("""
            SELECT r FROM FolderWebhookRule r
            JOIN FETCH r.folder f
            WHERE r.enabled = TRUE
              AND f.path NOT LIKE '/0/%'
              AND (f.id = :folderId OR (r.includeSubfolders = TRUE AND :folderPath LIKE CONCAT(f.path, '%')))
            ORDER BY r.id ASC
            """)
    List<FolderWebhookRule> findMatchingActiveRules(@Param("folderId") int folderId,
                                                    @Param("folderPath") String folderPath);
}

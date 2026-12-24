package com.hnp.filemanagement.access.persistence;

import com.hnp.filemanagement.access.domain.AccessShare;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * The shares of one file or one folder, for whoever gives and takes them back. In every query the kind of target or of
 * recipient that is not asked about is {@code 0}, which no row has - never null, a type PostgreSQL cannot infer there
 * (issue 87). Whom a share reaches is not asked here but in {@code AccessShareSql}.
 */
public interface AccessShareRepository extends JpaRepository<AccessShare, Integer> {

    /** Every share of the target, ended ones included, newest first, with all a list shows. */
    @Query("""
            SELECT s FROM AccessShare s
            LEFT JOIN FETCH s.user LEFT JOIN FETCH s.role LEFT JOIN FETCH s.unit
            JOIN FETCH s.createdBy LEFT JOIN FETCH s.createdByApiKey
            WHERE s.file.id = :fileId OR s.folder.id = :folderId
            ORDER BY s.createdAt DESC, s.id DESC
            """)
    List<AccessShare> findOfTarget(@Param("fileId") int fileId, @Param("folderId") int folderId);

    /** One share, only through the target it is of: a share's id says nothing about any other file. */
    @Query("""
            SELECT s FROM AccessShare s
            LEFT JOIN FETCH s.user LEFT JOIN FETCH s.role LEFT JOIN FETCH s.unit
            JOIN FETCH s.createdBy LEFT JOIN FETCH s.createdByApiKey
            WHERE s.externalId = :externalId AND (s.file.id = :fileId OR s.folder.id = :folderId)
            """)
    Optional<AccessShare> findOne(@Param("externalId") String externalId, @Param("fileId") int fileId,
                                  @Param("folderId") int folderId);

    /** The share of this target to this recipient, if it was given already. */
    @Query("""
            SELECT s FROM AccessShare s
            LEFT JOIN FETCH s.user LEFT JOIN FETCH s.role LEFT JOIN FETCH s.unit
            JOIN FETCH s.createdBy LEFT JOIN FETCH s.createdByApiKey
            WHERE (s.file.id = :fileId OR s.folder.id = :folderId)
              AND (s.user.id = :userId OR s.role.id = :roleId OR s.unit.id = :unitId)
            """)
    Optional<AccessShare> findGiven(@Param("fileId") int fileId, @Param("folderId") int folderId, @Param("userId") int userId,
                                    @Param("roleId") int roleId, @Param("unitId") int unitId);
}

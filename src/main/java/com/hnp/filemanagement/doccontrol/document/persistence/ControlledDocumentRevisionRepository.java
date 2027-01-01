package com.hnp.filemanagement.doccontrol.document.persistence;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import java.util.Set;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentRevision;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ControlledDocumentRevisionRepository extends JpaRepository<ControlledDocumentRevision, Integer> {
    Optional<ControlledDocumentRevision> findByExternalId(String externalId);
    List<ControlledDocumentRevision> findByDocumentIdOrderByRevisionNumberDesc(int documentId);
    Optional<ControlledDocumentRevision> findByDocumentIdAndStatus(int documentId, String status);

    /** The revision in force of each of these documents: one array parameter, for an export asks for every one. */
    @Query(value = "SELECT r.* FROM controlled_document_revision r WHERE r.status = 'EFFECTIVE' AND r.document_id = ANY(:ids)",
            nativeQuery = true)
    List<ControlledDocumentRevision> findEffectiveOf(@Param("ids") Integer[] ids);

    List<ControlledDocumentRevision> findByCreatedByUserIdAndStatus(int createdByUserId, String status);
    boolean existsByFileDetailsId(int fileDetailsId);
    boolean existsBySignedFileInfoId(int signedFileInfoId);
    boolean existsBySignedFileDetailsId(int signedFileDetailsId);

    /**
     * Of these stored revisions, those every document revision using them - as its file or its signed copy -
     * has left behind ({@code SUPERSEDED}, {@code OBSOLETE}). Both ways through their partial indexes.
     */
    @Query(value = """
            SELECT d.id FROM file_details d
            CROSS JOIN LATERAL (
                SELECT r.status FROM controlled_document_revision r WHERE r.file_details_id = d.id
                UNION ALL
                SELECT r.status FROM controlled_document_revision r WHERE r.signed_file_details_id = d.id) used
            WHERE d.id IN (:ids)
            GROUP BY d.id
            HAVING bool_and(used.status IN ('SUPERSEDED', 'OBSOLETE'))
            """, nativeQuery = true)
    Set<Integer> findObsoleteFileDetailsIds(@Param("ids") Collection<Integer> ids);

    /** {@link #findObsoleteFileDetailsIds} for files: those whose latest version is among them. */
    @Query(value = """
            SELECT d.file_info_id FROM file_info f
            JOIN file_details d ON d.file_info_id = f.id AND d.version = f.last_version
            CROSS JOIN LATERAL (
                SELECT r.status FROM controlled_document_revision r WHERE r.file_details_id = d.id
                UNION ALL
                SELECT r.status FROM controlled_document_revision r WHERE r.signed_file_details_id = d.id) used
            WHERE f.id IN (:ids)
            GROUP BY d.file_info_id
            HAVING bool_and(used.status IN ('SUPERSEDED', 'OBSOLETE'))
            """, nativeQuery = true)
    Set<Integer> findFileIdsWhoseLatestVersionIsObsolete(@Param("ids") Collection<Integer> ids);
}

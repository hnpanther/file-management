package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsDocumentRevision;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsDocumentRevisionRepository extends JpaRepository<ImsDocumentRevision, Integer> {
    Optional<ImsDocumentRevision> findByExternalId(String externalId);
    List<ImsDocumentRevision> findByDocumentIdOrderByRevisionNumberDesc(int documentId);
    Optional<ImsDocumentRevision> findByDocumentIdAndStatus(int documentId, String status);
    List<ImsDocumentRevision> findByStatus(String status);
    boolean existsByFileDetailsId(int fileDetailsId);
    boolean existsBySignedFileInfoId(int signedFileInfoId);
    boolean existsBySignedFileDetailsId(int signedFileDetailsId);
}

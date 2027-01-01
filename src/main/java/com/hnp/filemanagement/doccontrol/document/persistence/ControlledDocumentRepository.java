package com.hnp.filemanagement.doccontrol.document.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocument;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface ControlledDocumentRepository extends JpaRepository<ControlledDocument, Integer> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ControlledDocument> findForUpdateByExternalId(String externalId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ControlledDocument> findForUpdateById(Integer id);

    Optional<ControlledDocument> findByExternalId(String externalId);
    Optional<ControlledDocument> findByCodeIgnoreCase(String code);
    boolean existsByFileInfoId(int fileInfoId);
    long countByDocumentTypeIgnoreCase(String documentType);

    @Query("SELECT UPPER(d.documentType), COUNT(d) FROM ControlledDocument d GROUP BY UPPER(d.documentType)")
    List<Object[]> countGroupedByDocumentType();
}

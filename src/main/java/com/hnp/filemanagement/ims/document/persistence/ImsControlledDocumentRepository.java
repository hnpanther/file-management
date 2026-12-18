package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsControlledDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsControlledDocumentRepository extends JpaRepository<ImsControlledDocument, Integer> {
    Optional<ImsControlledDocument> findByExternalId(String externalId);
    Optional<ImsControlledDocument> findByCodeIgnoreCase(String code);
    List<ImsControlledDocument> findAllByOrderByCodeAsc();
    boolean existsByFileInfoId(int fileInfoId);
}

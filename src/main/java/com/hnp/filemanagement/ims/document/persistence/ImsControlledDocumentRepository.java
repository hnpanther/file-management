package com.hnp.filemanagement.ims.document.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsControlledDocumentRepository extends JpaRepository<ImsControlledDocument, Integer> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ImsControlledDocument> findForUpdateByExternalId(String externalId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<ImsControlledDocument> findForUpdateById(Integer id);

    Optional<ImsControlledDocument> findByExternalId(String externalId);
    Optional<ImsControlledDocument> findByCodeIgnoreCase(String code);
    List<ImsControlledDocument> findAllByOrderByCodeAsc();
    boolean existsByFileInfoId(int fileInfoId);
}

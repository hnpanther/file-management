package com.hnp.filemanagement.ims.core.persistence;

import com.hnp.filemanagement.ims.core.domain.ImsDocumentLink;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsDocumentLinkRepository extends JpaRepository<ImsDocumentLink, Integer> {
    Optional<ImsDocumentLink> findByExternalId(String externalId);
    List<ImsDocumentLink> findBySubjectTypeAndSubjectIdOrderByCreatedAtDesc(String subjectType, int subjectId);
    boolean existsByFileInfoId(int fileInfoId);
    boolean existsByFileDetailsId(int fileDetailsId);
}

package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsFormSubmission;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsFormSubmissionRepository extends JpaRepository<ImsFormSubmission, Integer> {
    Optional<ImsFormSubmission> findByExternalId(String externalId);
    List<ImsFormSubmission> findAllByOrderByCreatedAtDescIdDesc();
    List<ImsFormSubmission> findByTemplateVersionIdOrderByCreatedAtDescIdDesc(int templateVersionId);
    boolean existsByGeneratedFileInfoId(int fileInfoId);
    boolean existsByGeneratedFileDetailsId(int fileDetailsId);
}

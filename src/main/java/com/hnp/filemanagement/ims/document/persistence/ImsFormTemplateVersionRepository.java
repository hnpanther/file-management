package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsFormTemplateVersion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsFormTemplateVersionRepository extends JpaRepository<ImsFormTemplateVersion, Integer> {
    Optional<ImsFormTemplateVersion> findByExternalId(String externalId);
    List<ImsFormTemplateVersion> findByTemplateIdOrderByVersionNumberDesc(int templateId);
    Optional<ImsFormTemplateVersion> findFirstByTemplateIdAndStatusOrderByVersionNumberDesc(int templateId, String status);
    boolean existsByDocxFileInfoId(int fileInfoId);
    boolean existsByDocxFileDetailsId(int fileDetailsId);
}

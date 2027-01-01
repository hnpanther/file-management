package com.hnp.filemanagement.wordtemplate.persistence;

import com.hnp.filemanagement.wordtemplate.domain.WordTemplateVersion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface WordTemplateVersionRepository extends JpaRepository<WordTemplateVersion, Integer> {
    Optional<WordTemplateVersion> findByExternalId(String externalId);
    List<WordTemplateVersion> findByTemplateIdOrderByVersionNumberDesc(int templateId);
    Optional<WordTemplateVersion> findFirstByTemplateIdAndStatusOrderByVersionNumberDesc(int templateId, String status);
    List<WordTemplateVersion> findByStatusAndTemplateIdInOrderByVersionNumberAsc(String status, java.util.Collection<Integer> templateIds);
    boolean existsByDocxFileInfoId(int fileInfoId);
    boolean existsByDocxFileDetailsId(int fileDetailsId);
}

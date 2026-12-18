package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsFormTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsFormTemplateRepository extends JpaRepository<ImsFormTemplate, Integer> {
    Optional<ImsFormTemplate> findByExternalId(String externalId);
    Optional<ImsFormTemplate> findByTemplateKeyIgnoreCase(String key);
    List<ImsFormTemplate> findAllByOrderByTitleAsc();
}

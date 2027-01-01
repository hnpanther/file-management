package com.hnp.filemanagement.wordtemplate.persistence;

import com.hnp.filemanagement.wordtemplate.domain.WordTemplate;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface WordTemplateRepository extends JpaRepository<WordTemplate, Integer> {
    Optional<WordTemplate> findByExternalId(String externalId);
    Optional<WordTemplate> findByTemplateKeyIgnoreCase(String key);
    List<WordTemplate> findAllByOrderByTitleAsc();
}

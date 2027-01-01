package com.hnp.filemanagement.doccontrol.document.persistence;

import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentType;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ControlledDocumentTypeRepository extends JpaRepository<ControlledDocumentType, Integer> {

    List<ControlledDocumentType> findAllByOrderByActiveDescTitleAsc();

    List<ControlledDocumentType> findByActiveTrueOrderByTitleAsc();

    Optional<ControlledDocumentType> findByCodePrefixIgnoreCase(String codePrefix);
}

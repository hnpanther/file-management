package com.hnp.filemanagement.ims.core.persistence;

import com.hnp.filemanagement.ims.core.domain.ImsStandardEdition;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsStandardEditionRepository extends JpaRepository<ImsStandardEdition, Integer> {
    Optional<ImsStandardEdition> findByStandardIdAndEditionCodeIgnoreCase(int standardId, String editionCode);
    List<ImsStandardEdition> findAllByOrderByStandardIdAscEditionCodeDesc();
    List<ImsStandardEdition> findByStandardIdOrderByEditionCodeDesc(int standardId);
}

package com.hnp.filemanagement.ims.core.persistence;

import com.hnp.filemanagement.ims.core.domain.ImsClause;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsClauseRepository extends JpaRepository<ImsClause, Integer> {
    Optional<ImsClause> findByEditionIdAndCodeIgnoreCase(int editionId, String code);
    List<ImsClause> findByEditionIdOrderByCodeAsc(int editionId);
    List<ImsClause> findAllByOrderByEditionIdAscCodeAsc();
}

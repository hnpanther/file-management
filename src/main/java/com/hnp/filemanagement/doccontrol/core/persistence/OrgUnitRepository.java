package com.hnp.filemanagement.doccontrol.core.persistence;

import com.hnp.filemanagement.doccontrol.core.domain.OrgUnit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OrgUnitRepository extends JpaRepository<OrgUnit, Integer> {
    Optional<OrgUnit> findByExternalId(String externalId);
    Optional<OrgUnit> findByCodeIgnoreCase(String code);
    List<OrgUnit> findAllByOrderByPathAsc();
    List<OrgUnit> findByActiveTrueOrderByPathAsc();
    boolean existsByParentId(int parentId);
}

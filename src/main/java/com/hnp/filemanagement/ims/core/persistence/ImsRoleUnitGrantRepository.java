package com.hnp.filemanagement.ims.core.persistence;

import com.hnp.filemanagement.ims.core.domain.ImsRoleUnitGrant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ImsRoleUnitGrantRepository extends JpaRepository<ImsRoleUnitGrant, Integer> {
    List<ImsRoleUnitGrant> findByRoleIdIn(Collection<Integer> roleIds);
    List<ImsRoleUnitGrant> findAllByOrderByRoleIdAscOrgUnitIdAsc();
    Optional<ImsRoleUnitGrant> findByRoleIdAndOrgUnitIdAndVerb(int roleId, int orgUnitId, String verb);
}

package com.hnp.filemanagement.doccontrol.core.persistence;

import com.hnp.filemanagement.doccontrol.core.domain.DocControlRoleUnitGrant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface DocControlRoleUnitGrantRepository extends JpaRepository<DocControlRoleUnitGrant, Integer> {
    List<DocControlRoleUnitGrant> findByRoleIdIn(Collection<Integer> roleIds);
    List<DocControlRoleUnitGrant> findAllByOrderByRoleIdAscOrgUnitIdAsc();
    Optional<DocControlRoleUnitGrant> findByRoleIdAndOrgUnitIdAndVerb(int roleId, int orgUnitId, String verb);
}

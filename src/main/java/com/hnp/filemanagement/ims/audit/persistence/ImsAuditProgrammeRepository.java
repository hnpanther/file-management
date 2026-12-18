package com.hnp.filemanagement.ims.audit.persistence;

import com.hnp.filemanagement.ims.audit.domain.ImsAuditProgramme;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsAuditProgrammeRepository extends JpaRepository<ImsAuditProgramme, Integer> {
    Optional<ImsAuditProgramme> findByExternalId(String externalId);
    List<ImsAuditProgramme> findAllByOrderByJalaliYearDescIdDesc();
}

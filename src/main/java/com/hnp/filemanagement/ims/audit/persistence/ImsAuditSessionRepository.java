package com.hnp.filemanagement.ims.audit.persistence;

import com.hnp.filemanagement.ims.audit.domain.ImsAuditSession;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsAuditSessionRepository extends JpaRepository<ImsAuditSession, Integer> {
    Optional<ImsAuditSession> findByExternalId(String externalId);
    List<ImsAuditSession> findByProgrammeIdOrderByPlannedDateAscIdAsc(int programmeId);
    List<ImsAuditSession> findAllByOrderByIdDesc();
}

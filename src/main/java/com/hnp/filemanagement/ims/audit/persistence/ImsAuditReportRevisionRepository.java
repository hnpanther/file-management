package com.hnp.filemanagement.ims.audit.persistence;

import com.hnp.filemanagement.ims.audit.domain.ImsAuditReportRevision;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ImsAuditReportRevisionRepository extends JpaRepository<ImsAuditReportRevision, Integer> {
    List<ImsAuditReportRevision> findBySessionIdOrderByRevisionNumberDesc(int sessionId);
}

package com.hnp.filemanagement.ims.audit.persistence;

import com.hnp.filemanagement.ims.audit.domain.ImsAuditorAssignment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ImsAuditorAssignmentRepository extends JpaRepository<ImsAuditorAssignment, Integer> {
    List<ImsAuditorAssignment> findBySessionIdOrderByIdAsc(int sessionId);
    boolean existsBySessionIdAndUserId(int sessionId, int userId);
}

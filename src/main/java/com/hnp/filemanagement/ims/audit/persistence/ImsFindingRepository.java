package com.hnp.filemanagement.ims.audit.persistence;

import com.hnp.filemanagement.ims.audit.domain.ImsFinding;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsFindingRepository extends JpaRepository<ImsFinding, Integer> {
    Optional<ImsFinding> findByExternalId(String externalId);
    List<ImsFinding> findBySessionIdOrderByIdAsc(int sessionId);
    long countByStatusIn(List<String> statuses);
}

package com.hnp.filemanagement.ims.audit.persistence;

import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import java.util.Collection;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditSession;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsAuditSessionRepository extends JpaRepository<ImsAuditSession, Integer> {
    Optional<ImsAuditSession> findByExternalId(String externalId);
    List<ImsAuditSession> findByProgrammeIdOrderByPlannedDateAscIdAsc(int programmeId);
    List<ImsAuditSession> findAllByOrderByIdDesc();

    int countByProgrammeId(Integer programmeId);

    interface SessionCount {
        Integer getProgrammeId();
        long getSessions();
    }

    /** How many sessions each of these programmes has - one statement for a list, not one a row. */
    @Query("""
            SELECT s.programmeId AS programmeId, COUNT(s) AS sessions FROM ImsAuditSession s
            WHERE s.programmeId IN :programmeIds GROUP BY s.programmeId
            """)
    List<SessionCount> countByProgramme(@Param("programmeIds") Collection<Integer> programmeIds);
}

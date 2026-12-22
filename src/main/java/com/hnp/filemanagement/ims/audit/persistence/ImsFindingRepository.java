package com.hnp.filemanagement.ims.audit.persistence;

import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import java.util.Collection;
import com.hnp.filemanagement.ims.audit.domain.ImsFinding;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ImsFindingRepository extends JpaRepository<ImsFinding, Integer> {
    Optional<ImsFinding> findByExternalId(String externalId);
    List<ImsFinding> findBySessionIdOrderByIdAsc(int sessionId);
    long countByStatusIn(List<String> statuses);

    interface FindingCount {
        Integer getSessionId();
        long getFindings();
        long getNonconformities();
    }

    /**
     * The findings of each of these sessions, counted - one statement for a list, not one a row.
     * ISO rule (8.16): only MAJ and MIN are nonconformities; REFERENCE never is.
     */
    @Query("""
            SELECT f.sessionId AS sessionId, COUNT(f) AS findings,
                   SUM(CASE WHEN f.findingType IN ('MAJ', 'MIN') THEN 1L ELSE 0L END) AS nonconformities
            FROM ImsFinding f WHERE f.sessionId IN :sessionIds GROUP BY f.sessionId
            """)
    List<FindingCount> countBySession(@Param("sessionIds") Collection<Integer> sessionIds);
}

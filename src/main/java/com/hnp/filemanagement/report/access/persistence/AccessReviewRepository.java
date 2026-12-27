package com.hnp.filemanagement.report.access.persistence;

import org.springframework.data.domain.Limit;
import com.hnp.filemanagement.report.access.domain.AccessReview;
import com.hnp.filemanagement.report.access.domain.AccessReviewSubjectKind;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * Persistence for periodic access review sign-offs (roadmap 13.7).
 */
public interface AccessReviewRepository extends JpaRepository<AccessReview, Integer> {

    @Query("""
            SELECT r FROM AccessReview r
            JOIN FETCH r.reviewedBy
            WHERE r.subjectKind = :kind
              AND ((:subjectId IS NULL AND r.subjectId IS NULL) OR r.subjectId = :subjectId)
            ORDER BY r.reviewedAt DESC, r.id DESC
            """)
    List<AccessReview> findHistory(@Param("kind") AccessReviewSubjectKind kind,
                                   @Param("subjectId") Integer subjectId);

    default Optional<AccessReview> findLatest(AccessReviewSubjectKind kind, Integer subjectId) {
        List<AccessReview> rows = findHistory(kind, subjectId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    @Query("""
            SELECT r FROM AccessReview r
            JOIN FETCH r.reviewedBy
            ORDER BY r.reviewedAt DESC, r.id DESC
            """)
    List<AccessReview> findRecent(Limit limit);
}

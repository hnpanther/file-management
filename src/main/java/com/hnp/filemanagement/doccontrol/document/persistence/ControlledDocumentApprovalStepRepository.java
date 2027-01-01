package com.hnp.filemanagement.doccontrol.document.persistence;

import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentApprovalStep;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.Query;

public interface ControlledDocumentApprovalStepRepository extends JpaRepository<ControlledDocumentApprovalStep, Integer> {
    Optional<ControlledDocumentApprovalStep> findByExternalId(String externalId);
    List<ControlledDocumentApprovalStep> findByRevisionIdOrderByReviewCycleDescStepOrderAscIdAsc(int revisionId);
    List<ControlledDocumentApprovalStep> findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(int revisionId, int reviewCycle);
    List<ControlledDocumentApprovalStep> findByRevisionIdInOrderByReviewCycleDescStepOrderAscIdAsc(Collection<Integer> revisionIds);
    List<ControlledDocumentApprovalStep> findByApproverUserIdAndStatusOrderByCreatedAtDesc(int approverUserId, String status);

    @Query("""
            select distinct s.revisionId from ControlledDocumentApprovalStep s, ControlledDocumentRevision r
            where s.revisionId = r.id and r.documentId = :documentId
            and s.approverUserId = :userId and s.reviewCycle = r.reviewCycle
            and r.status <> 'DRAFT' and s.status in ('PENDING','APPROVED','RETURNED')
            """)
    Set<Integer> readableRevisionIds(int documentId, int userId);

    @Query("""
            select distinct r.documentId from ControlledDocumentApprovalStep s, ControlledDocumentRevision r
            where s.revisionId = r.id and s.approverUserId = :userId and s.reviewCycle = r.reviewCycle
            and r.status <> 'DRAFT' and s.status in ('PENDING','APPROVED','RETURNED')
            """)
    Set<Integer> readableDocumentIds(int userId);

    @Query("""
            select count(s) > 0 from ControlledDocumentApprovalStep s, ControlledDocumentRevision r
            where s.revisionId = r.id and r.documentId = :documentId and s.approverUserId = :userId
            """)
    boolean wasAssigned(int documentId, int userId);
}

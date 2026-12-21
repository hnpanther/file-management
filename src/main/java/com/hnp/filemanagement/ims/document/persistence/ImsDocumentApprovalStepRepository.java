package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsDocumentApprovalStep;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.Query;

public interface ImsDocumentApprovalStepRepository extends JpaRepository<ImsDocumentApprovalStep, Integer> {
    Optional<ImsDocumentApprovalStep> findByExternalId(String externalId);
    List<ImsDocumentApprovalStep> findByRevisionIdOrderByReviewCycleDescStepOrderAscIdAsc(int revisionId);
    List<ImsDocumentApprovalStep> findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(int revisionId, int reviewCycle);
    List<ImsDocumentApprovalStep> findByRevisionIdInOrderByReviewCycleDescStepOrderAscIdAsc(Collection<Integer> revisionIds);
    List<ImsDocumentApprovalStep> findByApproverUserIdAndStatusOrderByCreatedAtDesc(int approverUserId, String status);

    @Query("""
            select distinct s.revisionId from ImsDocumentApprovalStep s, ImsDocumentRevision r
            where s.revisionId = r.id and r.documentId = :documentId
            and s.approverUserId = :userId and s.reviewCycle = r.reviewCycle
            and r.status <> 'DRAFT' and s.status in ('PENDING','APPROVED','RETURNED')
            """)
    Set<Integer> readableRevisionIds(int documentId, int userId);

    @Query("""
            select distinct r.documentId from ImsDocumentApprovalStep s, ImsDocumentRevision r
            where s.revisionId = r.id and s.approverUserId = :userId and s.reviewCycle = r.reviewCycle
            and r.status <> 'DRAFT' and s.status in ('PENDING','APPROVED','RETURNED')
            """)
    Set<Integer> readableDocumentIds(int userId);

    @Query("""
            select count(s) > 0 from ImsDocumentApprovalStep s, ImsDocumentRevision r
            where s.revisionId = r.id and r.documentId = :documentId and s.approverUserId = :userId
            """)
    boolean wasAssigned(int documentId, int userId);
}

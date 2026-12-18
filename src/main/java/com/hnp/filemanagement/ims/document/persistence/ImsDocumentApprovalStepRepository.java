package com.hnp.filemanagement.ims.document.persistence;

import com.hnp.filemanagement.ims.document.domain.ImsDocumentApprovalStep;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ImsDocumentApprovalStepRepository extends JpaRepository<ImsDocumentApprovalStep, Integer> {
    Optional<ImsDocumentApprovalStep> findByExternalId(String externalId);
    List<ImsDocumentApprovalStep> findByRevisionIdOrderByReviewCycleDescStepOrderAscIdAsc(int revisionId);
    List<ImsDocumentApprovalStep> findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(int revisionId, int reviewCycle);
    List<ImsDocumentApprovalStep> findByRevisionIdInOrderByReviewCycleDescStepOrderAscIdAsc(Collection<Integer> revisionIds);
    List<ImsDocumentApprovalStep> findByApproverUserIdAndStatusOrderByCreatedAtDesc(int approverUserId, String status);
}

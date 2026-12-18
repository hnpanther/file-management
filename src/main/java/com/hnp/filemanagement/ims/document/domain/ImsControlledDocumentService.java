package com.hnp.filemanagement.ims.document.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsNumberingService;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.ImsScopeService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.persistence.ImsControlledDocumentRepository;
import com.hnp.filemanagement.ims.document.persistence.ImsDocumentApprovalStepRepository;
import com.hnp.filemanagement.ims.document.persistence.ImsDocumentRevisionRepository;
import com.hnp.filemanagement.ims.port.ImsAuditPort;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskPriority;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * ISO 9001 §7.5 Controlled Document & Revision Lifecycle service (roadmap 8.19).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>System-wide unique document code (issued centrally via {@link ImsNumberingService} or verified unique).</li>
 *   <li>Multi-approver review cycles between {@code DRAFT}, {@code IN_REVIEW}, and {@code APPROVED}:
 *       the IMS coordinator assigns approvers, can dynamically add/replace/remove pending approvers
 *       mid-cycle (e.g., if someone leaves or is on leave), approvers can approve or return with
 *       feedback, and the IMS coordinator can return a revision to {@code DRAFT} for editing.</li>
 *   <li>Optional Apache POI signature stamping onto the final Word ({@code .docx}) document so the
 *       draft remains unsigned while the final approved/effective copy embeds all approver signatures.</li>
 *   <li>At most one {@code EFFECTIVE} revision per document: publishing a new revision atomically
 *       supersedes the prior effective revision in the same transaction, backed by DB partial unique index.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class ImsControlledDocumentService {

    public static final String SUBJECT_TYPE = "CONTROLLED_DOCUMENT";
    private static final Set<String> VALID_TYPES = Set.of("PR", "WI", "BL", "FR", "PL", "ST");

    public record ApproverSpec(int approverUserId, String roleLabel) {}

    public record ApprovalStepDTO(
            int id, String externalId, int reviewCycle, int stepOrder, String roleLabel,
            int approverUserId, String approverName, String status, String decisionComment,
            Instant decidedAt, String decidedByName, String replacedByName, String changeReason,
            boolean canDecideByViewer
    ) {}

    public record PendingApprovalDTO(
            String documentExternalId, String documentCode, String documentTitle,
            String revisionExternalId, String revisionLabel, int reviewCycle,
            String stepExternalId, int stepOrder, String roleLabel, Instant assignedAt
    ) {}

    public record ControlledDocumentDTO(
            int id, String externalId, String code, String documentType, String title,
            Integer ownerUnitId, String ownerUnitName, Integer folderId, String folderLabel,
            Integer fileInfoId, int reviewCycleMonths, LocalDate nextReviewDate,
            String status, ImsConfidentiality confidentiality,
            String effectiveRevisionLabel, Instant createdAt
    ) {}

    public record RevisionDTO(
            int id, String externalId, int revisionNumber, String revisionLabel,
            String changeSummary, String status, int reviewCycle, String returnedReason,
            LocalDate effectiveFrom, Instant supersededAt,
            String approvedByName, Instant approvedAt, String publishedByName, Instant publishedAt,
            ImsDocumentPort.DocumentRef fileRef, ImsDocumentPort.DocumentRef signedFileRef,
            List<ApprovalStepDTO> approvalSteps, boolean hasReturnedSteps, boolean allActiveStepsApproved,
            Instant createdAt
    ) {}

    private final ImsControlledDocumentRepository documentRepository;
    private final ImsDocumentRevisionRepository revisionRepository;
    private final ImsDocumentApprovalStepRepository approvalStepRepository;
    private final ImsUserSignatureService signatureService;
    private final DocxTemplateEngine docxTemplateEngine;
    private final ImsNumberingService numberingService;
    private final OrgUnitService orgUnitService;
    private final ImsScopeService scopeService;
    private final ImsRecordEventService eventService;
    private final ImsDocumentPort documentPort;
    private final ImsIdentityPort identityPort;
    private final ImsAuditPort auditPort;
    private final WorkTaskService workTaskService;
    private final NotificationService notificationService;
    private final JalaliDate jalaliDate;
    private final Clock clock;

    public ImsControlledDocumentService(ImsControlledDocumentRepository documentRepository,
                                        ImsDocumentRevisionRepository revisionRepository,
                                        ImsDocumentApprovalStepRepository approvalStepRepository,
                                        ImsUserSignatureService signatureService,
                                        DocxTemplateEngine docxTemplateEngine,
                                        ImsNumberingService numberingService,
                                        OrgUnitService orgUnitService,
                                        ImsScopeService scopeService,
                                        ImsRecordEventService eventService,
                                        ImsDocumentPort documentPort,
                                        ImsIdentityPort identityPort,
                                        ImsAuditPort auditPort,
                                        WorkTaskService workTaskService,
                                        NotificationService notificationService,
                                        JalaliDate jalaliDate,
                                        Clock clock) {
        this.documentRepository = documentRepository;
        this.revisionRepository = revisionRepository;
        this.approvalStepRepository = approvalStepRepository;
        this.signatureService = signatureService;
        this.docxTemplateEngine = docxTemplateEngine;
        this.numberingService = numberingService;
        this.orgUnitService = orgUnitService;
        this.scopeService = scopeService;
        this.eventService = eventService;
        this.documentPort = documentPort;
        this.identityPort = identityPort;
        this.auditPort = auditPort;
        this.workTaskService = workTaskService;
        this.notificationService = notificationService;
        this.jalaliDate = jalaliDate;
        this.clock = clock;
    }

    public List<ControlledDocumentDTO> listVisible(int principalId) {
        Map<Integer, OrgUnitService.OrgUnitDTO> units = orgUnitService.mapAll();
        return documentRepository.findAllByOrderByCodeAsc().stream()
                .filter(d -> scopeService.canRead(principalId, d.getOwnerUnitId(), d.getConfidentiality(),
                        isParticipant(d, principalId)))
                .map(d -> toDto(d, units, principalId))
                .toList();
    }

    public ControlledDocumentDTO getByExternalId(String externalId, int principalId) {
        ImsControlledDocument doc = requireByExternalId(externalId);
        scopeService.requireRead(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(),
                isParticipant(doc, principalId), "controlled document " + doc.getCode());
        return toDto(doc, orgUnitService.mapAll(), principalId);
    }

    public List<RevisionDTO> listRevisions(String docExternalId, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        scopeService.requireRead(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(),
                isParticipant(doc, principalId), "controlled document " + doc.getCode());
        List<ImsDocumentRevision> revs = revisionRepository.findByDocumentIdOrderByRevisionNumberDesc(doc.getId());
        if (revs.isEmpty()) {
            return List.of();
        }
        List<Integer> revIds = revs.stream().map(ImsDocumentRevision::getId).toList();
        List<ImsDocumentApprovalStep> allSteps =
                approvalStepRepository.findByRevisionIdInOrderByReviewCycleDescStepOrderAscIdAsc(revIds);
        Map<Integer, List<ImsDocumentApprovalStep>> stepsByRev = allSteps.stream()
                .collect(Collectors.groupingBy(ImsDocumentApprovalStep::getRevisionId, LinkedHashMap::new, Collectors.toList()));

        Set<Integer> userIds = new HashSet<>();
        for (ImsDocumentRevision r : revs) {
            if (r.getApprovedByUserId() != null) userIds.add(r.getApprovedByUserId());
            if (r.getPublishedByUserId() != null) userIds.add(r.getPublishedByUserId());
        }
        for (ImsDocumentApprovalStep st : allSteps) {
            userIds.add(st.getApproverUserId());
            if (st.getDecidedByUserId() != null) userIds.add(st.getDecidedByUserId());
            if (st.getReplacedByUserId() != null) userIds.add(st.getReplacedByUserId());
        }
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(userIds);
        boolean viewerAdmin = identityPort.isAdmin(principalId);

        List<RevisionDTO> result = new ArrayList<>(revs.size());
        for (ImsDocumentRevision r : revs) {
            List<ImsDocumentApprovalStep> revSteps = stepsByRev.getOrDefault(r.getId(), List.of());
            List<ApprovalStepDTO> stepDtos = revSteps.stream().map(st -> new ApprovalStepDTO(
                    st.getId(), st.getExternalId(), st.getReviewCycle(), st.getStepOrder(), st.getRoleLabel(),
                    st.getApproverUserId(), nameOf(users, st.getApproverUserId()), st.getStatus(),
                    st.getDecisionComment(), st.getDecidedAt(),
                    nameOf(users, st.getDecidedByUserId()), nameOf(users, st.getReplacedByUserId()),
                    st.getChangeReason(),
                    "IN_REVIEW".equals(r.getStatus()) && "PENDING".equals(st.getStatus())
                            && st.getReviewCycle() == r.getReviewCycle()
                            && (st.getApproverUserId().equals(principalId) || viewerAdmin)
            )).toList();

            List<ImsDocumentApprovalStep> activeCycleSteps = revSteps.stream()
                    .filter(st -> st.getReviewCycle() == r.getReviewCycle())
                    .filter(st -> !"REPLACED".equals(st.getStatus()) && !"REMOVED".equals(st.getStatus()))
                    .toList();
            boolean hasReturned = activeCycleSteps.stream().anyMatch(st -> "RETURNED".equals(st.getStatus()));
            boolean allApproved = !activeCycleSteps.isEmpty()
                    && activeCycleSteps.stream().allMatch(st -> "APPROVED".equals(st.getStatus()));

            ImsDocumentPort.DocumentRef fileRef = r.getFileDetailsId() != null
                    ? documentPort.resolveForViewer(null, r.getFileDetailsId(), principalId)
                    : documentPort.resolveForViewer(doc.getFileInfoId(), null, principalId);
            ImsDocumentPort.DocumentRef signedRef = (r.getSignedFileInfoId() != null || r.getSignedFileDetailsId() != null)
                    ? documentPort.resolveForViewer(r.getSignedFileInfoId(), r.getSignedFileDetailsId(), principalId)
                    : null;

            result.add(new RevisionDTO(
                    r.getId(), r.getExternalId(), r.getRevisionNumber(), r.getRevisionLabel(),
                    r.getChangeSummary(), r.getStatus(), r.getReviewCycle(), r.getReturnedReason(),
                    r.getEffectiveFrom(), r.getSupersededAt(),
                    nameOf(users, r.getApprovedByUserId()), r.getApprovedAt(),
                    nameOf(users, r.getPublishedByUserId()), r.getPublishedAt(),
                    fileRef, signedRef, stepDtos, hasReturned, allApproved, r.getCreatedAt()));
        }
        return result;
    }

    /** Lists controlled document approval steps currently awaiting the given user's decision (for /ims/inbox). */
    public List<PendingApprovalDTO> listPendingApprovalsForUser(int userId) {
        List<ImsDocumentApprovalStep> pending =
                approvalStepRepository.findByApproverUserIdAndStatusOrderByCreatedAtDesc(userId, "PENDING");
        if (pending.isEmpty()) {
            return List.of();
        }
        List<PendingApprovalDTO> out = new ArrayList<>();
        for (ImsDocumentApprovalStep step : pending) {
            ImsDocumentRevision rev = revisionRepository.findById(step.getRevisionId()).orElse(null);
            if (rev == null || !"IN_REVIEW".equals(rev.getStatus()) || rev.getReviewCycle() != step.getReviewCycle()) {
                continue;
            }
            ImsControlledDocument doc = documentRepository.findById(rev.getDocumentId()).orElse(null);
            if (doc == null) {
                continue;
            }
            out.add(new PendingApprovalDTO(
                    doc.getExternalId(), doc.getCode(), doc.getTitle(),
                    rev.getExternalId(), rev.getRevisionLabel(), rev.getReviewCycle(),
                    step.getExternalId(), step.getStepOrder(), step.getRoleLabel(), step.getCreatedAt()));
        }
        return out;
    }

    @Transactional
    public ControlledDocumentDTO create(String documentType, String customCode, String title,
                                        Integer ownerUnitId, Integer folderId, Integer fileInfoId,
                                        Integer initialFileDetailsId, int reviewCycleMonths,
                                        ImsConfidentiality confidentiality, int principalId) {
        String type = documentType == null ? "PR" : documentType.trim().toUpperCase();
        if (!VALID_TYPES.contains(type)) {
            throw new InvalidDataException("invalid document type: " + documentType);
        }
        if (title == null || title.isBlank()) {
            throw new InvalidDataException("document title is required", "ims.error.requiredField");
        }
        ImsConfidentiality conf = confidentiality != null ? confidentiality : ImsConfidentiality.ORDINARY;
        scopeService.requireWrite(principalId, ownerUnitId, conf, false, "new controlled document");

        String unitScope = "ORG";
        if (ownerUnitId != null) {
            unitScope = orgUnitService.requireById(ownerUnitId).code();
        }
        String code = (customCode != null && !customCode.isBlank())
                ? customCode.trim().toUpperCase()
                : numberingService.nextCode(type, unitScope);
        if (documentRepository.findByCodeIgnoreCase(code).isPresent()) {
            throw new DuplicateResourceException("controlled document code already exists: " + code);
        }

        Integer effectiveFolderId = folderId != null ? folderId
                : documentPort.ensureImsSubfolder("Controlled-Documents", principalId).orElse(null);
        if (effectiveFolderId != null) {
            documentPort.requireWritableFolder(effectiveFolderId, principalId);
        }
        if (fileInfoId != null) {
            documentPort.requireReadable(fileInfoId, initialFileDetailsId, principalId);
        }

        Instant now = Instant.now(clock);
        ImsControlledDocument doc = new ImsControlledDocument();
        doc.setExternalId(UUID.randomUUID().toString());
        doc.setCode(code);
        doc.setDocumentType(type);
        doc.setTitle(title.trim());
        doc.setOwnerUnitId(ownerUnitId);
        doc.setFolderId(effectiveFolderId);
        doc.setFileInfoId(fileInfoId);
        doc.setReviewCycleMonths(Math.max(1, Math.min(reviewCycleMonths <= 0 ? 12 : reviewCycleMonths, 120)));
        doc.setStatus("DRAFT");
        doc.setConfidentiality(conf);
        doc.setCreatedByUserId(principalId);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        documentRepository.save(doc);

        if (initialFileDetailsId != null) {
            createRevisionInternal(doc, initialFileDetailsId, "نسخه اولیه سند", principalId, now);
        }

        eventService.record(SUBJECT_TYPE, doc.getId(), "CREATE", null, "DRAFT", principalId, null,
                Map.of("code", code, "type", type));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.CREATE, principalId,
                "CREATE CONTROLLED DOCUMENT", "Create controlled document " + code);
        return toDto(doc, orgUnitService.mapAll(), principalId);
    }

    @Transactional
    public RevisionDTO addRevision(String docExternalId, Integer fileDetailsId, String changeSummary, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        scopeService.requireWrite(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(),
                doc.getCreatedByUserId().equals(principalId), "controlled document " + doc.getCode());
        if ("OBSOLETE".equals(doc.getStatus())) {
            throw new BusinessException("cannot add a revision to an obsolete document");
        }
        if (fileDetailsId != null) {
            ImsDocumentPort.DocumentRef ref = documentPort.resolveForViewer(null, fileDetailsId, principalId);
            if (!ref.accessible() || ref.fileInfoId() == null) {
                throw new InvalidDataException("selected DMS file revision is not readable: id=" + fileDetailsId);
            }
            if (doc.getFileInfoId() == null) {
                doc.setFileInfoId(ref.fileInfoId());
            }
        }
        Instant now = Instant.now(clock);
        ImsDocumentRevision rev = createRevisionInternal(doc, fileDetailsId, changeSummary, principalId, now);
        eventService.record(SUBJECT_TYPE, doc.getId(), "ADD_REVISION", doc.getStatus(), doc.getStatus(),
                principalId, changeSummary, Map.of("revision", rev.getRevisionLabel()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "ADD CONTROLLED DOCUMENT REVISION", "Add " + rev.getRevisionLabel() + " to " + doc.getCode());
        return new RevisionDTO(rev.getId(), rev.getExternalId(), rev.getRevisionNumber(), rev.getRevisionLabel(),
                rev.getChangeSummary(), rev.getStatus(), rev.getReviewCycle(), rev.getReturnedReason(),
                rev.getEffectiveFrom(), rev.getSupersededAt(),
                null, null, null, null,
                documentPort.resolveForViewer(doc.getFileInfoId(), rev.getFileDetailsId(), principalId),
                null, List.of(), false, false, rev.getCreatedAt());
    }

    /** Updates the attached DMS file revision and/or summary while a controlled document revision is in {@code DRAFT}. */
    @Transactional
    public void updateDraftRevision(String docExternalId, String revExternalId,
                                    Integer fileDetailsId, String changeSummary, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"DRAFT".equals(rev.getStatus())) {
            throw new BusinessException("only DRAFT revisions can be edited");
        }
        if (fileDetailsId != null) {
            ImsDocumentPort.DocumentRef ref = documentPort.resolveForViewer(null, fileDetailsId, principalId);
            if (!ref.accessible() || ref.fileInfoId() == null) {
                throw new InvalidDataException("selected DMS file revision is not readable: id=" + fileDetailsId);
            }
            rev.setFileDetailsId(fileDetailsId);
            // Any earlier signed artifact belongs to the prior draft content and must be regenerated after approval.
            rev.setSignedFileInfoId(null);
            rev.setSignedFileDetailsId(null);
        }
        if (changeSummary != null && !changeSummary.isBlank()) {
            rev.setChangeSummary(changeSummary.trim());
        }
        eventService.record(SUBJECT_TYPE, doc.getId(), "UPDATE_DRAFT_REVISION", "DRAFT", "DRAFT",
                principalId, changeSummary, Map.of("revision", rev.getRevisionLabel()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE DRAFT REVISION", "Update draft " + doc.getCode() + " " + rev.getRevisionLabel());
    }

    @Transactional
    public void submitRevisionForReview(String docExternalId, String revExternalId, int principalId) {
        submitRevisionForReview(docExternalId, revExternalId, List.of(), principalId);
    }

    /**
     * Moves a {@code DRAFT} revision into {@code IN_REVIEW}, optionally assigning an ordered list
     * of approvers (creating approval steps, work tasks in each approver's inbox, and notifications).
     */
    @Transactional
    public void submitRevisionForReview(String docExternalId, String revExternalId,
                                        List<ApproverSpec> approvers, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"DRAFT".equals(rev.getStatus())) {
            throw new BusinessException("only DRAFT revisions can be submitted for review");
        }
        List<ImsDocumentApprovalStep> priorSteps =
                approvalStepRepository.findByRevisionIdOrderByReviewCycleDescStepOrderAscIdAsc(rev.getId());
        if (!priorSteps.isEmpty()) {
            rev.setReviewCycle(rev.getReviewCycle() + 1);
        }
        rev.setReturnedReason(null);
        rev.setStatus("IN_REVIEW");
        revisionRepository.saveAndFlush(rev);

        Instant now = Instant.now(clock);
        int order = 1;
        if (approvers != null) {
            for (ApproverSpec spec : approvers) {
                if (spec == null || spec.approverUserId() <= 0) {
                    continue;
                }
                createApprovalStepInternal(doc, rev, order++, spec.approverUserId(), spec.roleLabel(), principalId, now);
            }
        }

        eventService.record(SUBJECT_TYPE, doc.getId(), "SUBMIT_REVISION", "DRAFT", "IN_REVIEW",
                principalId, null, Map.of(
                        "revision", rev.getRevisionLabel(),
                        "reviewCycle", rev.getReviewCycle(),
                        "approverCount", order - 1));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "SUBMIT REVISION FOR REVIEW", "Submit " + doc.getCode() + " " + rev.getRevisionLabel()
                        + " (cycle " + rev.getReviewCycle() + ", approvers=" + (order - 1) + ")");
    }

    /** Adds a new approver step mid-cycle while the revision is in {@code IN_REVIEW}. */
    @Transactional
    public ApprovalStepDTO addApproverStep(String docExternalId, String revExternalId,
                                           int approverUserId, String roleLabel, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus())) {
            throw new BusinessException("approvers can only be added while revision is IN_REVIEW");
        }
        List<ImsDocumentApprovalStep> currentSteps =
                approvalStepRepository.findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle());
        int nextOrder = currentSteps.stream().mapToInt(ImsDocumentApprovalStep::getStepOrder).max().orElse(0) + 1;
        Instant now = Instant.now(clock);
        ImsDocumentApprovalStep step = createApprovalStepInternal(doc, rev, nextOrder, approverUserId, roleLabel, principalId, now);

        eventService.record(SUBJECT_TYPE, doc.getId(), "ADD_APPROVER", "IN_REVIEW", "IN_REVIEW",
                principalId, step.getRoleLabel(), Map.of("revision", rev.getRevisionLabel(), "approverUserId", approverUserId));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "ADD DOCUMENT APPROVER", "Add approver user=" + approverUserId + " to " + doc.getCode() + " " + rev.getRevisionLabel());

        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(List.of(approverUserId));
        return new ApprovalStepDTO(step.getId(), step.getExternalId(), step.getReviewCycle(), step.getStepOrder(),
                step.getRoleLabel(), step.getApproverUserId(), nameOf(users, approverUserId), step.getStatus(),
                null, null, null, null, null, approverUserId == principalId || identityPort.isAdmin(principalId));
    }

    /**
     * Replaces a pending or returned approver mid-cycle (e.g., when an employee leaves or is on leave),
     * preserving the original step as {@code REPLACED} in the audit trail and creating a fresh step for the replacement.
     */
    @Transactional
    public ApprovalStepDTO replaceApproverStep(String docExternalId, String revExternalId, String stepExternalId,
                                               int newApproverUserId, String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to replace an approver", "ims.error.reasonRequired");
        }
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus())) {
            throw new BusinessException("approvers can only be replaced while revision is IN_REVIEW");
        }
        ImsDocumentApprovalStep oldStep = requireApprovalStep(rev, stepExternalId);
        if (!"PENDING".equals(oldStep.getStatus()) && !"RETURNED".equals(oldStep.getStatus())) {
            throw new BusinessException("only PENDING or RETURNED approval steps can be replaced");
        }
        if (oldStep.getApproverUserId().equals(newApproverUserId)) {
            throw new InvalidDataException("replacement approver must be a different user", "ims.document.error.sameApprover");
        }

        Instant now = Instant.now(clock);
        oldStep.setStatus("REPLACED");
        oldStep.setReplacedByUserId(newApproverUserId);
        oldStep.setChangeReason(reason.trim());
        oldStep.setDecidedAt(now);
        oldStep.setDecidedByUserId(principalId);
        oldStep.setUpdatedAt(now);
        if (oldStep.getWorkTaskId() != null) {
            workTaskService.cancelExternally(oldStep.getWorkTaskId(), "جایگزینی تأییدکننده: " + reason.trim(), principalId);
        }

        ImsDocumentApprovalStep replacement = createApprovalStepInternal(
                doc, rev, oldStep.getStepOrder(), newApproverUserId, oldStep.getRoleLabel(), principalId, now);

        eventService.record(SUBJECT_TYPE, doc.getId(), "REPLACE_APPROVER", "IN_REVIEW", "IN_REVIEW",
                principalId, reason.trim(), Map.of(
                        "revision", rev.getRevisionLabel(),
                        "fromUserId", oldStep.getApproverUserId(),
                        "toUserId", newApproverUserId));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "REPLACE DOCUMENT APPROVER", "Replace approver " + oldStep.getApproverUserId()
                        + " with " + newApproverUserId + " on " + doc.getCode() + " " + rev.getRevisionLabel());

        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(List.of(newApproverUserId));
        return new ApprovalStepDTO(replacement.getId(), replacement.getExternalId(), replacement.getReviewCycle(),
                replacement.getStepOrder(), replacement.getRoleLabel(), replacement.getApproverUserId(),
                nameOf(users, newApproverUserId), replacement.getStatus(), null, null, null, null, null,
                newApproverUserId == principalId || identityPort.isAdmin(principalId));
    }

    /**
     * Removes a pending or returned approver step mid-cycle (marking it {@code REMOVED} with reason).
     * If all remaining active approvers in the current cycle have already approved, the revision
     * advances automatically to {@code APPROVED}.
     */
    @Transactional
    public void removeApproverStep(String docExternalId, String revExternalId, String stepExternalId,
                                   String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to remove an approver", "ims.error.reasonRequired");
        }
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus())) {
            throw new BusinessException("approvers can only be removed while revision is IN_REVIEW");
        }
        ImsDocumentApprovalStep step = requireApprovalStep(rev, stepExternalId);
        if (!"PENDING".equals(step.getStatus()) && !"RETURNED".equals(step.getStatus())) {
            throw new BusinessException("only PENDING or RETURNED approval steps can be removed");
        }

        Instant now = Instant.now(clock);
        step.setStatus("REMOVED");
        step.setChangeReason(reason.trim());
        step.setDecidedAt(now);
        step.setDecidedByUserId(principalId);
        step.setUpdatedAt(now);
        if (step.getWorkTaskId() != null) {
            workTaskService.cancelExternally(step.getWorkTaskId(), "حذف از چرخه تأیید: " + reason.trim(), principalId);
        }

        eventService.record(SUBJECT_TYPE, doc.getId(), "REMOVE_APPROVER", "IN_REVIEW", "IN_REVIEW",
                principalId, reason.trim(), Map.of("revision", rev.getRevisionLabel(), "approverUserId", step.getApproverUserId()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "REMOVE DOCUMENT APPROVER", "Remove approver " + step.getApproverUserId()
                        + " from " + doc.getCode() + " " + rev.getRevisionLabel());

        evaluateAndAutoApproveIfComplete(doc, rev, principalId, now);
    }

    /**
     * Records an assigned approver's decision ({@code approved=true} to approve, or {@code false}
     * to return with mandatory feedback to {@code IN_REVIEW}).
     */
    @Transactional
    public void decideApprovalStep(String docExternalId, String revExternalId, String stepExternalId,
                                   boolean approved, String comment, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus())) {
            throw new BusinessException("approval decisions are only accepted while revision is IN_REVIEW");
        }
        ImsDocumentApprovalStep step = requireApprovalStep(rev, stepExternalId);
        if (step.getReviewCycle() != rev.getReviewCycle()) {
            throw new BusinessException("cannot decide an approval step from an older review cycle");
        }
        if (!"PENDING".equals(step.getStatus())) {
            throw new BusinessException("approval step is already " + step.getStatus());
        }
        if (!step.getApproverUserId().equals(principalId) && !identityPort.isAdmin(principalId)) {
            throw new AccessDeniedException("only the assigned approver may decide this step");
        }
        if (!approved && (comment == null || comment.isBlank())) {
            throw new InvalidDataException("comment is required when returning a document revision",
                    "ims.error.reasonRequired");
        }

        Instant now = Instant.now(clock);
        String cleanComment = comment != null && !comment.isBlank() ? comment.trim() : null;
        step.setStatus(approved ? "APPROVED" : "RETURNED");
        step.setDecisionComment(cleanComment);
        step.setDecidedAt(now);
        step.setDecidedByUserId(principalId);
        step.setUpdatedAt(now);

        if (approved) {
            if (step.getWorkTaskId() != null) {
                workTaskService.completeExternally(step.getWorkTaskId(), cleanComment, principalId);
            }
            eventService.record(SUBJECT_TYPE, doc.getId(), "APPROVER_APPROVED", "IN_REVIEW", "IN_REVIEW",
                    principalId, cleanComment, Map.of("revision", rev.getRevisionLabel(), "step", step.getRoleLabel()));
            auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                    "APPROVER APPROVED DOCUMENT", "Approver user=" + principalId + " approved " + doc.getCode() + " " + rev.getRevisionLabel());

            evaluateAndAutoApproveIfComplete(doc, rev, principalId, now);
        } else {
            if (step.getWorkTaskId() != null) {
                workTaskService.cancelExternally(step.getWorkTaskId(), "برگشت داده شد: " + cleanComment, principalId);
            }
            rev.setReturnedReason(cleanComment);
            eventService.record(SUBJECT_TYPE, doc.getId(), "APPROVER_RETURNED", "IN_REVIEW", "IN_REVIEW",
                    principalId, cleanComment, Map.of("revision", rev.getRevisionLabel(), "step", step.getRoleLabel()));
            auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                    "APPROVER RETURNED DOCUMENT", "Approver user=" + principalId + " returned " + doc.getCode() + " " + rev.getRevisionLabel());

            notifyCoordinatorAndAuthor(doc, rev, NotificationKind.DOCUMENT_RETURNED,
                    "برگشت سند برای بازبینی: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                    step.getRoleLabel() + ": " + cleanComment, principalId);
        }
    }

    /**
     * Returns a revision from {@code IN_REVIEW} (or {@code APPROVED}) back to {@code DRAFT} so the
     * author can edit/replace the document file and re-submit into a new review cycle.
     */
    @Transactional
    public void returnRevisionToDraft(String docExternalId, String revExternalId, String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to return a revision to DRAFT", "ims.error.reasonRequired");
        }
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus()) && !"APPROVED".equals(rev.getStatus())) {
            throw new BusinessException("only IN_REVIEW or APPROVED revisions can be returned to DRAFT");
        }
        String from = rev.getStatus();
        Instant now = Instant.now(clock);
        List<ImsDocumentApprovalStep> active =
                approvalStepRepository.findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle());
        for (ImsDocumentApprovalStep st : active) {
            if ("PENDING".equals(st.getStatus())) {
                st.setStatus("REMOVED");
                st.setChangeReason("برگشت سند به پیش‌نویس: " + reason.trim());
                st.setDecidedAt(now);
                st.setDecidedByUserId(principalId);
                st.setUpdatedAt(now);
                if (st.getWorkTaskId() != null) {
                    workTaskService.cancelExternally(st.getWorkTaskId(), "برگشت سند به پیش‌نویس: " + reason.trim(), principalId);
                }
            }
        }

        rev.setStatus("DRAFT");
        rev.setReturnedReason(reason.trim());
        rev.setApprovedAt(null);
        rev.setApprovedByUserId(null);

        eventService.record(SUBJECT_TYPE, doc.getId(), "RETURN_TO_DRAFT", from, "DRAFT",
                principalId, reason.trim(), Map.of("revision", rev.getRevisionLabel(), "reviewCycle", rev.getReviewCycle()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "RETURN REVISION TO DRAFT", "Return " + doc.getCode() + " " + rev.getRevisionLabel() + " to DRAFT");

        if (!rev.getCreatedByUserId().equals(principalId)) {
            notificationService.notifyUser(rev.getCreatedByUserId(), NotificationKind.DOCUMENT_RETURNED,
                    "برگشت سند به پیش‌نویس برای ویرایش: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                    reason.trim(), SUBJECT_TYPE, doc.getId(), "/ims/documents/" + doc.getExternalId(), null);
        }
    }

    @Transactional
    public void approveRevision(String docExternalId, String revExternalId, String note, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus()) && !"DRAFT".equals(rev.getStatus())) {
            throw new BusinessException("revision cannot be approved from status " + rev.getStatus());
        }
        List<ImsDocumentApprovalStep> active = approvalStepRepository
                .findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle())
                .stream()
                .filter(st -> !"REPLACED".equals(st.getStatus()) && !"REMOVED".equals(st.getStatus()))
                .toList();
        boolean hasUnapproved = active.stream().anyMatch(st -> !"APPROVED".equals(st.getStatus()));
        if (hasUnapproved) {
            throw new BusinessException("all assigned approvers must approve (or be removed/replaced) before finalizing approval");
        }

        String from = rev.getStatus();
        Instant now = Instant.now(clock);
        rev.setStatus("APPROVED");
        rev.setApprovedByUserId(principalId);
        rev.setApprovedAt(now);
        eventService.record(SUBJECT_TYPE, doc.getId(), "APPROVE_REVISION", from, "APPROVED",
                principalId, note, Map.of("revision", rev.getRevisionLabel()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "APPROVE REVISION", "Approve " + doc.getCode() + " " + rev.getRevisionLabel());
    }

    /**
     * Generates a final signed Word ({@code .docx}) copy of an {@code APPROVED} or {@code EFFECTIVE}
     * revision by embedding the approval table and all approvers' uploaded signature images (via Apache POI),
     * storing it into DMS while keeping the original unsigned revision completely untouched.
     */
    @Transactional
    public ImsDocumentPort.StoredDocument generateSignedDocx(String docExternalId, String revExternalId, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"APPROVED".equals(rev.getStatus()) && !"EFFECTIVE".equals(rev.getStatus())) {
            throw new BusinessException("signed Word copy can only be generated for APPROVED or EFFECTIVE revisions");
        }
        if (rev.getFileDetailsId() == null) {
            throw new InvalidDataException("no Word (.docx) file is attached to this revision",
                    "ims.document.error.noDocxAttached");
        }
        ImsDocumentPort.DocumentRef ref = documentPort.resolveForViewer(null, rev.getFileDetailsId(), principalId);
        if (!ref.accessible() || ref.extension() == null || !"docx".equalsIgnoreCase(ref.extension())) {
            throw new InvalidDataException("attached revision must be a readable Word (.docx) file to embed signatures",
                    "ims.document.error.notDocx");
        }

        byte[] unsignedBytes = documentPort.readRevisionBytes(rev.getFileDetailsId(), principalId);

        List<ImsDocumentApprovalStep> approvedSteps = approvalStepRepository
                .findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle())
                .stream()
                .filter(st -> "APPROVED".equals(st.getStatus()))
                .sorted(Comparator.comparingInt(ImsDocumentApprovalStep::getStepOrder).thenComparingInt(ImsDocumentApprovalStep::getId))
                .toList();

        Set<Integer> signerIds = new HashSet<>();
        for (ImsDocumentApprovalStep st : approvedSteps) {
            signerIds.add(st.getApproverUserId());
        }
        if (signerIds.isEmpty() && rev.getApprovedByUserId() != null) {
            signerIds.add(rev.getApprovedByUserId());
        }
        if (signerIds.isEmpty()) {
            signerIds.add(principalId);
        }

        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(signerIds);
        Map<Integer, ImsUserSignatureService.SignatureDTO> signatures = signatureService.mapByUserIds(signerIds);

        List<DocxTemplateEngine.SignerStamp> stamps = new ArrayList<>();
        if (!approvedSteps.isEmpty()) {
            for (ImsDocumentApprovalStep st : approvedSteps) {
                int uid = st.getApproverUserId();
                ImsUserSignatureService.SignatureDTO sig = signatures.get(uid);
                stamps.add(new DocxTemplateEngine.SignerStamp(
                        st.getStepOrder(),
                        st.getRoleLabel(),
                        nameOf(users, uid),
                        sig != null ? sig.displayTitle() : null,
                        st.getDecidedAt() != null ? jalaliDate.format(st.getDecidedAt()) : "-",
                        st.getDecisionComment(),
                        sig != null ? sig.imageBytes() : null,
                        sig != null ? sig.contentType() : null));
            }
        } else {
            int uid = rev.getApprovedByUserId() != null ? rev.getApprovedByUserId() : principalId;
            ImsUserSignatureService.SignatureDTO sig = signatures.get(uid);
            Instant approvedAt = rev.getApprovedAt() != null ? rev.getApprovedAt() : Instant.now(clock);
            stamps.add(new DocxTemplateEngine.SignerStamp(
                    1, "تصویب نهایی", nameOf(users, uid),
                    sig != null ? sig.displayTitle() : null,
                    jalaliDate.format(approvedAt),
                    "تصویب شد",
                    sig != null ? sig.imageBytes() : null,
                    sig != null ? sig.contentType() : null));
        }

        byte[] signedDocx = docxTemplateEngine.stampApprovalSignatures(unsignedBytes,
                new DocxTemplateEngine.ApprovalStampRequest(
                        doc.getCode(), doc.getTitle(), rev.getRevisionLabel(), rev.getStatus(), stamps));

        Integer targetFolderId = doc.getFolderId() != null ? doc.getFolderId()
                : documentPort.ensureImsSubfolder("Controlled-Documents", principalId).orElse(null);
        if (targetFolderId == null) {
            throw new InvalidDataException("configure an IMS root folder in General Settings or assign a folder to this document first",
                    "ims.document.error.noTargetFolder");
        }

        String signedName = doc.getCode() + "-" + rev.getRevisionLabel() + "-signed.docx";
        ImsDocumentPort.StoredDocument stored = documentPort.storeGeneratedFile(
                targetFolderId, signedName, DocxTemplateEngine.DOCX_CONTENT_TYPE, signedDocx,
                "نسخه امضاشده سند کنترل‌شده " + doc.getCode() + " (" + rev.getRevisionLabel() + ")", principalId);

        rev.setSignedFileInfoId(stored.fileInfoId());
        rev.setSignedFileDetailsId(stored.fileDetailsId());
        revisionRepository.saveAndFlush(rev);

        eventService.record(SUBJECT_TYPE, doc.getId(), "STAMP_SIGNED_DOCX", rev.getStatus(), rev.getStatus(),
                principalId, signedName, Map.of(
                        "revision", rev.getRevisionLabel(),
                        "signedFileDetailsId", stored.fileDetailsId(),
                        "signerCount", stamps.size()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "STAMP SIGNED CONTROLLED DOCUMENT", "Generate signed docx " + signedName + " for " + doc.getCode());
        return stored;
    }

    /**
     * Publishes an {@code APPROVED} revision as {@code EFFECTIVE}, atomically superseding any
     * previously {@code EFFECTIVE} revision inside the same transaction (DOC-AC-02, DOC-AC-03).
     */
    @Transactional
    public void publishRevision(String docExternalId, String revExternalId, LocalDate effectiveFrom, int principalId) {
        publishRevision(docExternalId, revExternalId, effectiveFrom, false, principalId);
    }

    @Transactional
    public void publishRevision(String docExternalId, String revExternalId, LocalDate effectiveFrom,
                                boolean stampSignaturesIfDocx, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"APPROVED".equals(rev.getStatus())) {
            throw new BusinessException("only APPROVED revisions can be published as EFFECTIVE");
        }
        Instant now = Instant.now(clock);
        LocalDate effDate = effectiveFrom != null ? effectiveFrom : LocalDate.ofInstant(now, clock.getZone());

        // Supersede any existing effective revision FIRST and flush so partial unique index stays satisfied.
        revisionRepository.findByDocumentIdAndStatus(doc.getId(), "EFFECTIVE").ifPresent(prior -> {
            prior.setStatus("SUPERSEDED");
            prior.setSupersededAt(now);
            revisionRepository.saveAndFlush(prior);
        });

        rev.setStatus("EFFECTIVE");
        rev.setEffectiveFrom(effDate);
        rev.setPublishedByUserId(principalId);
        rev.setPublishedAt(now);
        revisionRepository.saveAndFlush(rev);

        String prevDocStatus = doc.getStatus();
        doc.setStatus("ACTIVE");
        doc.setNextReviewDate(effDate.plusMonths(doc.getReviewCycleMonths()));
        doc.setUpdatedAt(now);

        if (stampSignaturesIfDocx && rev.getFileDetailsId() != null) {
            ImsDocumentPort.DocumentRef ref = documentPort.resolveForViewer(null, rev.getFileDetailsId(), principalId);
            if (ref.accessible() && "docx".equalsIgnoreCase(ref.extension())) {
                generateSignedDocx(docExternalId, revExternalId, principalId);
            }
        }

        eventService.record(SUBJECT_TYPE, doc.getId(), "PUBLISH_REVISION", prevDocStatus, "ACTIVE",
                principalId, null, Map.of("revision", rev.getRevisionLabel(), "effectiveFrom", effDate.toString()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "PUBLISH CONTROLLED DOCUMENT", "Publish " + doc.getCode() + " " + rev.getRevisionLabel());

        if (!doc.getCreatedByUserId().equals(principalId)) {
            notificationService.notifyUser(doc.getCreatedByUserId(), NotificationKind.DOCUMENT_PUBLISHED,
                    "سند نافذ شد: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                    doc.getTitle(), SUBJECT_TYPE, doc.getId(), "/ims/documents/" + doc.getExternalId(), null);
        }
    }

    @Transactional
    public void markObsolete(String docExternalId, String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to obsolete a document", "ims.error.reasonRequired");
        }
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        Instant now = Instant.now(clock);
        revisionRepository.findByDocumentIdAndStatus(doc.getId(), "EFFECTIVE").ifPresent(prior -> {
            prior.setStatus("OBSOLETE");
            prior.setSupersededAt(now);
        });
        String from = doc.getStatus();
        doc.setStatus("OBSOLETE");
        doc.setUpdatedAt(now);
        eventService.record(SUBJECT_TYPE, doc.getId(), "OBSOLETE", from, "OBSOLETE", principalId, reason, null);
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "OBSOLETE CONTROLLED DOCUMENT", "Mark obsolete " + doc.getCode() + ": " + reason.trim());
    }

    /** Internal helper used when a Word form submission attaches a generated file to a controlled document. */
    @Transactional
    public void attachGeneratedRevision(int documentId, int fileInfoId, int fileDetailsId,
                                        String summary, int principalId) {
        ImsControlledDocument doc = documentRepository.findById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("controlled document not found, id=" + documentId));
        if (doc.getFileInfoId() == null) {
            doc.setFileInfoId(fileInfoId);
        }
        Instant now = Instant.now(clock);
        ImsDocumentRevision rev = createRevisionInternal(doc, fileDetailsId, summary, principalId, now);
        eventService.record(SUBJECT_TYPE, doc.getId(), "ATTACH_FORM_REVISION", doc.getStatus(), doc.getStatus(),
                principalId, summary, Map.of("revision", rev.getRevisionLabel(), "fileDetailsId", fileDetailsId));
    }

    // ------------------------------------------------------------------ internals

    private ImsDocumentApprovalStep createApprovalStepInternal(ImsControlledDocument doc, ImsDocumentRevision rev,
                                                               int stepOrder, int approverUserId, String roleLabel,
                                                               int principalId, Instant now) {
        String cleanRole = (roleLabel == null || roleLabel.isBlank()) ? "تأییدکننده" : roleLabel.trim();
        String linkUrl = "/ims/documents/" + doc.getExternalId();
        WorkTaskDTO task = workTaskService.createTask(
                SUBJECT_TYPE, doc.getId(), doc.getOwnerUnitId(), "DOCUMENT_APPROVAL",
                "بررسی و تأیید سند " + doc.getCode() + " (" + rev.getRevisionLabel() + ") — " + cleanRole,
                doc.getTitle(), approverUserId, principalId, WorkTaskPriority.HIGH, null, linkUrl, principalId);

        ImsDocumentApprovalStep step = new ImsDocumentApprovalStep();
        step.setExternalId(UUID.randomUUID().toString());
        step.setRevisionId(rev.getId());
        step.setReviewCycle(rev.getReviewCycle());
        step.setStepOrder(stepOrder);
        step.setRoleLabel(cleanRole);
        step.setApproverUserId(approverUserId);
        step.setStatus("PENDING");
        step.setWorkTaskId(task.id());
        step.setCreatedByUserId(principalId);
        step.setCreatedAt(now);
        step.setUpdatedAt(now);
        approvalStepRepository.save(step);

        notificationService.notifyUser(approverUserId, NotificationKind.DOCUMENT_REVIEW_REQUESTED,
                "درخواست تأیید سند: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                cleanRole + " — " + doc.getTitle(), SUBJECT_TYPE, doc.getId(), linkUrl,
                "doc-approval:" + step.getExternalId());
        return step;
    }

    private void evaluateAndAutoApproveIfComplete(ImsControlledDocument doc, ImsDocumentRevision rev,
                                                  int principalId, Instant now) {
        List<ImsDocumentApprovalStep> active = approvalStepRepository
                .findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle())
                .stream()
                .filter(st -> !"REPLACED".equals(st.getStatus()) && !"REMOVED".equals(st.getStatus()))
                .toList();
        if (!active.isEmpty() && active.stream().allMatch(st -> "APPROVED".equals(st.getStatus()))) {
            rev.setStatus("APPROVED");
            rev.setApprovedByUserId(principalId);
            rev.setApprovedAt(now);
            rev.setReturnedReason(null);
            eventService.record(SUBJECT_TYPE, doc.getId(), "APPROVE_REVISION", "IN_REVIEW", "APPROVED",
                    principalId, "تمامی تأییدکنندگان سند را تأیید کردند", Map.of("revision", rev.getRevisionLabel()));
            notifyCoordinatorAndAuthor(doc, rev, NotificationKind.DOCUMENT_APPROVED,
                    "تأیید کامل سند: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                    "همه تأییدکنندگان سند را تأیید کردند؛ آماده نافذسازی و درج امضا است.", principalId);
        }
    }

    private void notifyCoordinatorAndAuthor(ImsControlledDocument doc, ImsDocumentRevision rev,
                                            NotificationKind kind, String title, String body, int actorId) {
        Set<Integer> recipients = new HashSet<>();
        recipients.add(doc.getCreatedByUserId());
        recipients.add(rev.getCreatedByUserId());
        recipients.remove(actorId);
        String link = "/ims/documents/" + doc.getExternalId();
        for (int uid : recipients) {
            notificationService.notifyUser(uid, kind, title, body, SUBJECT_TYPE, doc.getId(), link, null);
        }
    }

    private boolean isParticipant(ImsControlledDocument doc, int userId) {
        if (Objects.equals(doc.getCreatedByUserId(), userId)) {
            return true;
        }
        List<ImsDocumentRevision> revs = revisionRepository.findByDocumentIdOrderByRevisionNumberDesc(doc.getId());
        if (revs.isEmpty()) {
            return false;
        }
        List<Integer> revIds = revs.stream().map(ImsDocumentRevision::getId).toList();
        return approvalStepRepository.findByRevisionIdInOrderByReviewCycleDescStepOrderAscIdAsc(revIds).stream()
                .anyMatch(st -> Objects.equals(st.getApproverUserId(), userId));
    }

    private ImsDocumentRevision createRevisionInternal(ImsControlledDocument doc, Integer fileDetailsId,
                                                       String changeSummary, int principalId, Instant now) {
        List<ImsDocumentRevision> existing = revisionRepository.findByDocumentIdOrderByRevisionNumberDesc(doc.getId());
        int nextNum = existing.isEmpty() ? 1 : existing.get(0).getRevisionNumber() + 1;
        ImsDocumentRevision rev = new ImsDocumentRevision();
        rev.setExternalId(UUID.randomUUID().toString());
        rev.setDocumentId(doc.getId());
        rev.setRevisionNumber(nextNum);
        rev.setRevisionLabel(String.format("Rev-%02d", nextNum));
        rev.setFileDetailsId(fileDetailsId);
        rev.setReviewCycle(1);
        rev.setChangeSummary(changeSummary != null && !changeSummary.isBlank() ? changeSummary.trim() : null);
        rev.setStatus("DRAFT");
        rev.setCreatedByUserId(principalId);
        rev.setCreatedAt(now);
        revisionRepository.save(rev);
        return rev;
    }

    private ImsControlledDocument requireByExternalId(String externalId) {
        return documentRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("controlled document not found, id=" + externalId));
    }

    private ImsDocumentRevision requireRevision(ImsControlledDocument doc, String revExternalId) {
        ImsDocumentRevision rev = revisionRepository.findByExternalId(revExternalId)
                .orElseThrow(() -> new ResourceNotFoundException("document revision not found"));
        if (!rev.getDocumentId().equals(doc.getId())) {
            throw new InvalidDataException("revision does not belong to document");
        }
        return rev;
    }

    private ImsDocumentApprovalStep requireApprovalStep(ImsDocumentRevision rev, String stepExternalId) {
        ImsDocumentApprovalStep step = approvalStepRepository.findByExternalId(stepExternalId)
                .orElseThrow(() -> new ResourceNotFoundException("approval step not found"));
        if (!step.getRevisionId().equals(rev.getId())) {
            throw new InvalidDataException("approval step does not belong to revision");
        }
        return step;
    }

    private ControlledDocumentDTO toDto(ImsControlledDocument d, Map<Integer, OrgUnitService.OrgUnitDTO> units, int principalId) {
        OrgUnitService.OrgUnitDTO unit = d.getOwnerUnitId() == null ? null : units.get(d.getOwnerUnitId());
        String folderLabel = d.getFolderId() == null ? null
                : documentPort.folderLabelIfReadable(d.getFolderId(), principalId).orElse(null);
        String effectiveRev = revisionRepository.findByDocumentIdAndStatus(d.getId(), "EFFECTIVE")
                .map(ImsDocumentRevision::getRevisionLabel).orElse(null);
        return new ControlledDocumentDTO(
                d.getId(), d.getExternalId(), d.getCode(), d.getDocumentType(), d.getTitle(),
                d.getOwnerUnitId(), unit != null ? unit.name() : null,
                d.getFolderId(), folderLabel, d.getFileInfoId(),
                d.getReviewCycleMonths(), d.getNextReviewDate(), d.getStatus(),
                d.getConfidentiality(), effectiveRev, d.getCreatedAt());
    }

    private static String nameOf(Map<Integer, ImsIdentityPort.UserSummary> users, Integer id) {
        if (id == null) return null;
        ImsIdentityPort.UserSummary u = users.get(id);
        return u != null ? u.displayLabel() : "#" + id;
    }
}

package com.hnp.filemanagement.doccontrol.document.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlNumberingService;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlRecordEventService;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlScopeService;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentRepository;
import com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentApprovalStepRepository;
import com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentRevisionRepository;
import com.hnp.filemanagement.doccontrol.port.DocControlAuditPort;
import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskPriority;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateEngine;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * ISO 9001 §7.5 Controlled Document & Revision Lifecycle service (roadmap 8.19).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>System-wide unique document code (issued centrally via {@link DocControlNumberingService} or verified unique).</li>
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
public class ControlledDocumentService {

    public static final String SUBJECT_TYPE = "CONTROLLED_DOCUMENT";
    public static final String TASK_KIND_CONTROL_CHECK = "DOCUMENT_CONTROL_CHECK";
    public static final String TASK_KIND_FINALIZE = "DOCUMENT_FINALIZE";
    public static final String TASK_KIND_DRAFT_REVISION = "DOCUMENT_DRAFT_REVISION";
    public static final Set<String> DOCUMENT_TASK_KINDS = Set.of(
            "DOCUMENT_APPROVAL", TASK_KIND_CONTROL_CHECK, TASK_KIND_FINALIZE, TASK_KIND_DRAFT_REVISION);
    private static final String RETURNED_TO_AUTHOR = "برگشت سند به پیش‌نویس: ";
    /** A label with one number at its end; one with several (a date, "2/3") says nothing certain. */
    private static final java.util.regex.Pattern LABEL_NUMBER = java.util.regex.Pattern.compile("\\P{Nd}*(\\p{Nd}{1,3})");

    public record DocumentInboxItemDTO(
            int taskId, String kind, String documentExternalId, String documentCode,
            String documentTitle, String title, String description, Instant createdAt
    ) {}

    public record ApproverSpec(int approverUserId, String roleLabel, int stageNumber, String stageRule) {
        public ApproverSpec(int approverUserId, String roleLabel) {
            this(approverUserId, roleLabel, 1, "ALL");
        }
    }

    public record ApprovalStepDTO(
            int id, String externalId, int reviewCycle, int stepOrder,
            int stageNumber, String stageRule, String roleLabel,
            int approverUserId, String approverName, String status, String decisionComment,
            Instant decidedAt, String decidedByName, String replacedByName, String changeReason,
            boolean canDecideByViewer
    ) {}

    public record PendingApprovalDTO(
            String documentExternalId, String documentCode, String documentTitle,
            String revisionExternalId, String revisionLabel, int reviewCycle,
            String stepExternalId, int stepOrder, int stageNumber, String stageRule,
            String roleLabel, Instant assignedAt
    ) {}

    public record ControlledDocumentDTO(
            int id, String externalId, String code, String documentType, String title,
            Integer ownerUnitId, String ownerUnitName, Integer folderId, String folderLabel,
            Integer fileInfoId, int reviewCycleMonths, LocalDate nextReviewDate,
            String status, Confidentiality confidentiality,
            String effectiveRevisionLabel, String effectiveRevisionExternalId,
            LocalDate effectiveFrom, boolean hasEffectiveFile, boolean hasEffectiveSignedFile,
            Instant createdAt
    ) {
        /** @param eff the revision in force, or null */
        static ControlledDocumentDTO of(ControlledDocument d, Map<Integer, OrgUnitService.OrgUnitDTO> units,
                                        String folderLabel, ControlledDocumentRevision eff) {
            OrgUnitService.OrgUnitDTO unit = d.getOwnerUnitId() == null ? null : units.get(d.getOwnerUnitId());
            return new ControlledDocumentDTO(
                    d.getId(), d.getExternalId(), d.getCode(), d.getDocumentType(), d.getTitle(),
                    d.getOwnerUnitId(), unit != null ? unit.name() : null,
                    d.getFolderId(), folderLabel, d.getFileInfoId(),
                    d.getReviewCycleMonths(), d.getNextReviewDate(), d.getStatus(),
                    d.getConfidentiality(),
                    eff != null ? eff.getRevisionLabel() : null,
                    eff != null ? eff.getExternalId() : null,
                    eff != null ? eff.getEffectiveFrom() : null,
                    eff != null && eff.getFileDetailsId() != null,
                    eff != null && eff.getSignedFileDetailsId() != null,
                    d.getCreatedAt());
        }
    }

    public record RevisionDTO(
            int id, String externalId, int revisionNumber, String revisionLabel,
            String changeSummary, String status, int reviewCycle, String approvalMode, String returnedReason,
            LocalDate effectiveFrom, Instant supersededAt,
            String approvedByName, Instant approvedAt, String publishedByName, Instant publishedAt,
            DocControlDocumentPort.DocumentRef fileRef, DocControlDocumentPort.DocumentRef signedFileRef,
            List<ApprovalStepDTO> approvalSteps, boolean hasReturnedSteps, boolean allActiveStepsApproved, boolean author,
            Instant createdAt, String authorName, boolean authorActive
    ) {
        /** Keep skipped peers and steps cancelled by the return, excluding deliberate removals. */
        public List<ApprovalStepDTO> previousRoute() {
            if (!"PENDING_CONTROL_CHECK".equals(status)) return List.of();
            return approvalSteps.stream()
                    .filter(step -> step.reviewCycle() == reviewCycle && !"REPLACED".equals(step.status()))
                    .filter(step -> !"REMOVED".equals(step.status()) || (step.changeReason() != null
                            && step.changeReason().startsWith(RETURNED_TO_AUTHOR)))
                    .sorted(Comparator.comparingInt(ApprovalStepDTO::stageNumber)
                            .thenComparingInt(ApprovalStepDTO::stepOrder))
                    .toList();
        }
    }

    private final ControlledDocumentRepository documentRepository;
    private final ControlledDocumentRevisionRepository revisionRepository;
    private final ControlledDocumentApprovalStepRepository approvalStepRepository;
    private final ControlledDocumentTypeService documentTypeService;
    private final UserSignatureService signatureService;
    private final DocxTemplateEngine docxTemplateEngine;
    private final DocControlNumberingService numberingService;
    private final OrgUnitService orgUnitService;
    private final DocControlScopeService scopeService;
    private final DocControlRecordEventService eventService;
    private final DocControlDocumentPort documentPort;
    private final DocControlIdentityPort identityPort;
    private final DocControlAuditPort auditPort;
    private final WorkTaskService workTaskService;
    private final NotificationService notificationService;
    private final JalaliDate jalaliDate;
    private final UiMessages messages;
    private final Clock clock;

    public ControlledDocumentService(ControlledDocumentRepository documentRepository,
                                        ControlledDocumentRevisionRepository revisionRepository,
                                        ControlledDocumentApprovalStepRepository approvalStepRepository,
                                        ControlledDocumentTypeService documentTypeService,
                                        UserSignatureService signatureService,
                                        DocxTemplateEngine docxTemplateEngine,
                                        DocControlNumberingService numberingService,
                                        OrgUnitService orgUnitService,
                                        DocControlScopeService scopeService,
                                        DocControlRecordEventService eventService,
                                        DocControlDocumentPort documentPort,
                                        DocControlIdentityPort identityPort,
                                        DocControlAuditPort auditPort,
                                        WorkTaskService workTaskService,
                                        NotificationService notificationService,
                                        JalaliDate jalaliDate,
                                        UiMessages messages,
                                        Clock clock) {
        this.documentRepository = documentRepository;
        this.revisionRepository = revisionRepository;
        this.approvalStepRepository = approvalStepRepository;
        this.documentTypeService = documentTypeService;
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
        this.messages = messages;
        this.clock = clock;
    }

    public List<OrgUnitService.OrgUnitDTO> selectableUnits(int userId, boolean writing) {
        return scopeService.selectableUnits(orgUnitService.listActive(), userId, writing,
                !writing || identityPort.hasAuthority(userId, "DOC_CONTROL_SUBMIT_DRAFT")
                        || identityPort.hasAuthority(userId, "DOC_CONTROL_DOCUMENT_MANAGE"));
    }

    public record AssignmentSummary(List<String> holders, boolean authorTask, boolean mayRevise,
                                    List<DocControlRecordEventService.EventDTO> events) {}

    public AssignmentSummary openAssignments(String externalId, int userId) {
        ControlledDocument doc = requireByExternalId(externalId);
        Set<Integer> assigned = readableRevisions(doc, userId);
        var events = eventService.historyOf(SUBJECT_TYPE, doc.getId());
        var tasks = workTaskService.listForSubject(SUBJECT_TYPE, doc.getId()).stream()
                .filter(task -> !task.status().isTerminal()).toList();
        if (!assigned.isEmpty()) {
            // A previous reviewer has no claim on another revision's change notes or task holders.
            var labels = revisionRepository.findAllById(assigned).stream()
                    .map(ControlledDocumentRevision::getRevisionLabel).collect(Collectors.toSet());
            events = events.stream().filter(event -> labels.contains(event.revisionLabel())).toList();
            var reviews = approvalStepRepository.findByRevisionIdInOrderByReviewCycleDescStepOrderAscIdAsc(assigned)
                    .stream().map(ControlledDocumentApprovalStep::getWorkTaskId).collect(Collectors.toSet());
            tasks = tasks.stream().filter(task -> reviews.contains(task.id())).toList();
        }
        return new AssignmentSummary(tasks.stream().map(WorkTaskDTO::assigneeName).distinct().toList(),
                tasks.stream().anyMatch(task -> TASK_KIND_DRAFT_REVISION.equals(task.kind())
                        && Objects.equals(task.assigneeUserId(), userId)), mayRevise(doc, userId), events);
    }

    private boolean mayRevise(ControlledDocument doc, int userId) {
        return Objects.equals(doc.getCreatedByUserId(), userId) || identityPort.isAdmin(userId);
    }

    private void requireRevisionAuthor(ControlledDocument doc, int principalId) {
        if (!mayRevise(doc, principalId)) {
            throw new AccessDeniedException("Only the document author or administrator may create a revision");
        }
    }

    @Transactional
    public java.util.Optional<ControlledDocumentDTO> openDocument(String externalId, int principalId) {
        ControlledDocument doc = requireByExternalId(externalId);
        if (!scopeService.canRead(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(), isParticipant(doc, principalId))
                && (!isCleared(doc, principalId) || approvalStepRepository.readableRevisionIds(doc.getId(), principalId).isEmpty())) {
            if (!approvalStepRepository.wasAssigned(doc.getId(), principalId)) {
                throw new AccessDeniedException("No document assignment or unit access");
            }
            notificationService.markLinkRead(principalId, "/document-control/documents/" + externalId);
            return java.util.Optional.empty();
        }
        notificationService.markLinkRead(principalId, "/document-control/documents/" + externalId);
        return java.util.Optional.of(toDto(doc, orgUnitService.mapAll(), principalId));
    }

    public String previewCode(String type, Integer ownerUnitId, int userId) {
        if (ownerUnitId != null) {
            scopeService.requireWrite(userId, ownerUnitId, Confidentiality.ORDINARY,
                    isOwnUnitDraftSubmitter(userId, ownerUnitId), "document numbering");
        }
        return peekNextCode(type, ownerUnitId);
    }

    /** Returns the probable next auto-issued unique document code without consuming the sequence. */
    public String peekNextCode(String documentType, Integer ownerUnitId) {
        String candidate = documentType == null || documentType.isBlank() ? "PR" : documentType.trim().toUpperCase();
        String type = documentTypeService.findByCodePrefix(candidate)
                .filter(ControlledDocumentType::isActive)
                .map(ControlledDocumentType::getCodePrefix)
                .orElseGet(() -> documentTypeService.listActive().stream()
                        .findFirst().map(ControlledDocumentTypeService.DocumentTypeDTO::codePrefix).orElse("PR"));
        String unitScope = "ORG";
        if (ownerUnitId != null) {
            unitScope = orgUnitService.requireById(ownerUnitId).code();
        }
        return numberingService.peekNextCode(type, unitScope);
    }

    /** The append-only event survives replacement or removal of the original reviewer. */
    public record Decision(String code, String title, String externalId, String revision, String status,
                           String comment, Instant decidedAt) {}

    public List<Decision> recentDecisions(int userId) {
        var decisions = eventService.recentDecisions(SUBJECT_TYPE, userId);
        if (decisions.isEmpty()) return List.of();
        var documents = documentRepository.findAllById(decisions.stream().map(DocControlRecordEventService.ReviewDecision::subjectId).toList())
                .stream().collect(Collectors.toMap(ControlledDocument::getId, doc -> doc));
        var scope = scopeService.readScope(userId, orgUnitService.mapAll().values());
        boolean coordinator = isImsDocumentCoordinator(userId);
        var readable = approvalStepRepository.readableDocumentIds(userId);
        return decisions.stream().filter(item -> documents.containsKey(item.subjectId())).map(item -> {
            var document = documents.get(item.subjectId());
            boolean canOpen = scope.allows(null, document.getConfidentiality(), true)
                    && (readable.contains(document.getId()) || scope.allows(document.getOwnerUnitId(),
                    document.getConfidentiality(), coordinator || document.getCreatedByUserId().equals(userId)));
            return new Decision(document.getCode(), canOpen ? document.getTitle() : null,
                    canOpen ? document.getExternalId() : null, item.revision(),
                    item.status(), item.comment(), item.decidedAt());
        }).toList();
    }

    /**
     * Whether the person is cleared for the document's level (issue 153). An assignment, a unit and the coordinator's part
     * say which documents are theirs to handle; none of them stands in for the clearance.
     */
    private boolean isCleared(ControlledDocument doc, int userId) {
        return scopeService.hasConfidentialityClearance(userId, doc.getConfidentiality());
    }

    private void requireCleared(ControlledDocument doc, int userId) {
        if (!isCleared(doc, userId)) {
            throw new AccessDeniedException("no clearance for the level of controlled document id=" + doc.getId());
        }
    }

    /** The people an approver of this document may be chosen from: active, and cleared for its level. */
    public List<DocControlIdentityPort.UserSummary> searchApprovers(String docExternalId, String query, int limit, int principalId) {
        ControlledDocument doc = requireByExternalId(docExternalId);
        readableRevisions(doc, principalId);
        return scopeService.searchCleared(query, limit, doc.getConfidentiality());
    }

    // An assignment grants access to that revision alone, including for reviewers outside the unit - whoever is cleared.
    private Set<Integer> readableRevisions(ControlledDocument doc, int userId) {
        requireCleared(doc, userId);
        if (scopeService.canRead(userId, doc.getOwnerUnitId(), doc.getConfidentiality(), isParticipant(doc, userId))) {
            return Set.of();
        }
        Set<Integer> assigned = approvalStepRepository.readableRevisionIds(doc.getId(), userId);
        if (assigned.isEmpty()) {
            throw new AccessDeniedException("No document assignment or unit access");
        }
        return assigned;
    }

    public DocControlDocumentPort.DownloadedDocument downloadRevision(String docExternalId, String revExternalId,
                                                               boolean signed, int principalId) {
        ControlledDocument doc = requireByExternalId(docExternalId);
        Set<Integer> assigned = readableRevisions(doc, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!assigned.isEmpty() && !assigned.contains(rev.getId())) {
            throw new AccessDeniedException("Revision is outside the assignment");
        }
        Integer detailsId = signed ? rev.getSignedFileDetailsId() : rev.getFileDetailsId();
        if (detailsId == null) {
            throw new ResourceNotFoundException("no file attached to revision " + rev.getRevisionLabel());
        }
        return documentPort.downloadControlledRevision(detailsId, principalId);
    }

    public ControlledDocumentDTO getByExternalId(String externalId, int principalId) {
        ControlledDocument doc = requireByExternalId(externalId);
        readableRevisions(doc, principalId);
        return toDto(doc, orgUnitService.mapAll(), principalId);
    }

    public List<RevisionDTO> listRevisions(String docExternalId, int principalId) {
        ControlledDocument doc = requireByExternalId(docExternalId);
        Set<Integer> assigned = readableRevisions(doc, principalId);
        List<ControlledDocumentRevision> revs = revisionRepository.findByDocumentIdOrderByRevisionNumberDesc(doc.getId());
        if (!assigned.isEmpty()) {
            revs = revs.stream().filter(r -> assigned.contains(r.getId())).toList();
        }
        if (revs.isEmpty()) {
            return List.of();
        }
        List<Integer> revIds = revs.stream().map(ControlledDocumentRevision::getId).toList();
        List<ControlledDocumentApprovalStep> allSteps =
                approvalStepRepository.findByRevisionIdInOrderByReviewCycleDescStepOrderAscIdAsc(revIds);
        Map<Integer, List<ControlledDocumentApprovalStep>> stepsByRev = allSteps.stream()
                .collect(Collectors.groupingBy(ControlledDocumentApprovalStep::getRevisionId, LinkedHashMap::new, Collectors.toList()));

        Set<Integer> userIds = new HashSet<>();
        for (ControlledDocumentRevision r : revs) {
            userIds.add(r.getCreatedByUserId());
            if (r.getApprovedByUserId() != null) userIds.add(r.getApprovedByUserId());
            if (r.getPublishedByUserId() != null) userIds.add(r.getPublishedByUserId());
        }
        for (ControlledDocumentApprovalStep st : allSteps) {
            userIds.add(st.getApproverUserId());
            if (st.getDecidedByUserId() != null) userIds.add(st.getDecidedByUserId());
            if (st.getReplacedByUserId() != null) userIds.add(st.getReplacedByUserId());
        }
        Map<Integer, DocControlIdentityPort.UserSummary> users = identityPort.findUsersById(userIds);
        boolean viewerAdmin = identityPort.isAdmin(principalId);
        Map<DocControlDocumentPort.FileKey, DocControlDocumentPort.DocumentRef> files = documentPort.resolveControlledForViewer(
                revs.stream().flatMap(r -> Stream.of(fileOf(doc, r), signedFileOf(r))).filter(Objects::nonNull)
                        .collect(Collectors.toSet()), principalId);

        List<RevisionDTO> result = new ArrayList<>(revs.size());
        for (ControlledDocumentRevision r : revs) {
            List<ControlledDocumentApprovalStep> revSteps = stepsByRev.getOrDefault(r.getId(), List.of());
            List<ApprovalStepDTO> stepDtos = revSteps.stream().map(st -> new ApprovalStepDTO(
                    st.getId(), st.getExternalId(), st.getReviewCycle(), st.getStepOrder(),
                    st.getStageNumber(), st.getStageRule(), st.getRoleLabel(),
                    st.getApproverUserId(), nameOf(users, st.getApproverUserId()), st.getStatus(),
                    st.getDecisionComment(), st.getDecidedAt(),
                    nameOf(users, st.getDecidedByUserId()), nameOf(users, st.getReplacedByUserId()),
                    st.getChangeReason(),
                    "IN_REVIEW".equals(r.getStatus()) && "PENDING".equals(st.getStatus())
                            && st.getReviewCycle() == r.getReviewCycle()
                            && (st.getApproverUserId().equals(principalId) || viewerAdmin)
            )).toList();

            List<ControlledDocumentApprovalStep> activeCycleSteps = revSteps.stream()
                    .filter(st -> st.getReviewCycle() == r.getReviewCycle())
                    .filter(st -> !"REPLACED".equals(st.getStatus()) && !"REMOVED".equals(st.getStatus()) && !"SKIPPED".equals(st.getStatus()))
                    .toList();
            boolean hasReturned = activeCycleSteps.stream().anyMatch(st -> "RETURNED".equals(st.getStatus()));
            boolean allApproved = !activeCycleSteps.isEmpty()
                    && activeCycleSteps.stream().allMatch(st -> "APPROVED".equals(st.getStatus()));

            DocControlDocumentPort.DocumentRef fileRef = files.get(fileOf(doc, r));
            DocControlDocumentPort.DocumentRef signedRef = files.get(signedFileOf(r));

            result.add(new RevisionDTO(
                    r.getId(), r.getExternalId(), r.getRevisionNumber(), r.getRevisionLabel(),
                    r.getChangeSummary(), r.getStatus(), r.getReviewCycle(), r.getApprovalMode(), r.getReturnedReason(),
                    r.getEffectiveFrom(), r.getSupersededAt(),
                    nameOf(users, r.getApprovedByUserId()), r.getApprovedAt(),
                    nameOf(users, r.getPublishedByUserId()), r.getPublishedAt(),
                    fileRef, signedRef, stepDtos, hasReturned, allApproved, Objects.equals(r.getCreatedByUserId(), principalId), r.getCreatedAt(),
                    nameOf(users, r.getCreatedByUserId()), isActive(users.get(r.getCreatedByUserId()))));
        }
        return result;
    }

    private static DocControlDocumentPort.FileKey fileOf(ControlledDocument doc, ControlledDocumentRevision r) {
        return r.getFileDetailsId() != null ? new DocControlDocumentPort.FileKey(null, r.getFileDetailsId())
                : new DocControlDocumentPort.FileKey(doc.getFileInfoId(), null);
    }

    /** The signed copy, or null where none was made. */
    private static DocControlDocumentPort.FileKey signedFileOf(ControlledDocumentRevision r) {
        return r.getSignedFileInfoId() == null && r.getSignedFileDetailsId() == null ? null
                : new DocControlDocumentPort.FileKey(r.getSignedFileInfoId(), r.getSignedFileDetailsId());
    }

    /** Lists controlled document approval steps currently awaiting the given user's decision (for /document-control/inbox). */
    public List<PendingApprovalDTO> listPendingApprovalsForUser(int userId) {
        List<ControlledDocumentApprovalStep> pending =
                approvalStepRepository.findByApproverUserIdAndStatusOrderByCreatedAtDesc(userId, "PENDING");
        if (pending.isEmpty()) {
            return List.of();
        }
        Map<Integer, ControlledDocumentRevision> revisions = revisionRepository.findAllById(
                        pending.stream().map(ControlledDocumentApprovalStep::getRevisionId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(ControlledDocumentRevision::getId, r -> r));
        Map<Integer, ControlledDocument> documents = documentRepository.findAllById(
                        revisions.values().stream().map(ControlledDocumentRevision::getDocumentId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(ControlledDocument::getId, d -> d));
        List<PendingApprovalDTO> out = new ArrayList<>();
        Map<Confidentiality, Boolean> cleared = new HashMap<>();
        for (ControlledDocumentApprovalStep step : pending) {
            ControlledDocumentRevision rev = revisions.get(step.getRevisionId());
            if (rev == null || !"IN_REVIEW".equals(rev.getStatus()) || rev.getReviewCycle() != step.getReviewCycle()) {
                continue;
            }
            ControlledDocument doc = documents.get(rev.getDocumentId());
            if (doc == null || !cleared.computeIfAbsent(doc.getConfidentiality(),
                    level -> scopeService.hasConfidentialityClearance(userId, level))) {
                continue;
            }
            out.add(new PendingApprovalDTO(
                    doc.getExternalId(), doc.getCode(), doc.getTitle(),
                    rev.getExternalId(), rev.getRevisionLabel(), rev.getReviewCycle(),
                    step.getExternalId(), step.getStepOrder(), step.getStageNumber(), step.getStageRule(),
                    step.getRoleLabel(), step.getCreatedAt()));
        }
        return out;
    }

    /**
     * Lists open controlled-document action items in {@code userId}'s inbox:
     * IMS manager initial checks ({@code DOCUMENT_CONTROL_CHECK}), finalization/publishing tasks
     * ({@code DOCUMENT_FINALIZE}), and returned drafts needing author revision ({@code DOCUMENT_DRAFT_REVISION}).
     */
    public List<DocumentInboxItemDTO> listDocumentInboxItemsForUser(int userId) {
        List<WorkTaskDTO> openDocTasks = workTaskService.listInbox(userId).stream()
                .filter(t -> !t.status().isTerminal())
                .filter(t -> SUBJECT_TYPE.equals(t.subjectType()))
                .filter(t -> TASK_KIND_CONTROL_CHECK.equals(t.kind())
                        || TASK_KIND_FINALIZE.equals(t.kind())
                        || TASK_KIND_DRAFT_REVISION.equals(t.kind()))
                .toList();
        if (openDocTasks.isEmpty()) {
            return List.of();
        }
        Set<Integer> docIds = openDocTasks.stream().map(WorkTaskDTO::subjectId).collect(Collectors.toSet());
        Map<Integer, ControlledDocument> docsById = documentRepository.findAllById(docIds).stream()
                .collect(Collectors.toMap(ControlledDocument::getId, d -> d));
        List<DocumentInboxItemDTO> out = new ArrayList<>(openDocTasks.size());
        Map<Confidentiality, Boolean> cleared = new HashMap<>();
        for (WorkTaskDTO t : openDocTasks) {
            ControlledDocument doc = docsById.get(t.subjectId());
            if (doc == null || !cleared.computeIfAbsent(doc.getConfidentiality(),
                    level -> scopeService.hasConfidentialityClearance(userId, level))) {
                continue;
            }
            out.add(new DocumentInboxItemDTO(
                    t.id(), t.kind(), doc.getExternalId(), doc.getCode(), doc.getTitle(),
                    t.title(), t.description(), t.createdAt()));
        }
        return out;
    }

    @Transactional
    public ControlledDocumentDTO create(String documentType, String customCode, String title,
                                        Integer ownerUnitId, Integer folderId, Integer fileInfoId,
                                        Integer initialFileDetailsId, int reviewCycleMonths,
                                        Confidentiality confidentiality, int principalId) {
        return createInternal(documentType, customCode, title, ownerUnitId,
                fileInfoId, initialFileDetailsId, null, null, null,
                reviewCycleMonths, confidentiality, principalId);
    }

    /**
     * Creates a new controlled document in {@code DRAFT} status with an optional directly uploaded
     * file (stored automatically in the owner unit's hierarchical DMS folder under the configured
     * IMS root folder, hidden from DMS search until published {@code EFFECTIVE}).
     */
    @Transactional
    public ControlledDocumentDTO createWithUpload(String documentType, String customCode, String title,
                                                  Integer ownerUnitId, String fileName, String contentType,
                                                  DocControlContent content, int reviewCycleMonths,
                                                  Confidentiality confidentiality, int principalId) {
        return createInternal(documentType, customCode, title, ownerUnitId,
                null, null, fileName, contentType, content,
                reviewCycleMonths, confidentiality, principalId);
    }

    private ControlledDocumentDTO createInternal(String documentType, String customCode, String title,
                                                 Integer ownerUnitId,
                                                 Integer fileInfoId, Integer initialFileDetailsId,
                                                 String uploadFileName, String uploadContentType, DocControlContent upload,
                                                 int reviewCycleMonths, Confidentiality confidentiality,
                                                 int principalId) {
        ControlledDocumentType docType = documentTypeService.requireActiveType(documentType);
        String type = docType.getCodePrefix().toUpperCase();
        int effectiveReviewMonths = reviewCycleMonths <= 0 ? docType.getReviewPeriodMonths() : reviewCycleMonths;
        if (title == null || title.isBlank()) {
            throw new InvalidDataException("document title is required", "docControl.error.requiredField");
        }
        Confidentiality conf = confidentiality != null ? confidentiality : Confidentiality.ORDINARY;
        if (ownerUnitId == null && !identityPort.isAdmin(principalId)) {
            throw new InvalidDataException("A unit is required", "docControl.error.unitRequired");
        }
        boolean ownUnitSubmitter = isOwnUnitDraftSubmitter(principalId, ownerUnitId);
        scopeService.requireWrite(principalId, ownerUnitId, conf, ownUnitSubmitter, "new controlled document");

        String unitScope = "ORG";
        if (ownerUnitId != null) {
            unitScope = orgUnitService.requireById(ownerUnitId).code();
        }
        if (customCode != null && !customCode.isBlank()
                && !identityPort.hasAuthority(principalId, "DOC_CONTROL_DOCUMENT_MANAGE")) {
            throw new AccessDeniedException("Only a document coordinator can override automatic numbering");
        }
        String code = (customCode != null && !customCode.isBlank())
                ? customCode.trim().toUpperCase()
                : numberingService.nextCode(type, unitScope);
        if (documentRepository.findByCodeIgnoreCase(code).isPresent()) {
            throw new DuplicateResourceException("controlled document code already exists: " + code);
        }

        int effectiveFolderId = resolveUnitDmsFolderId(ownerUnitId, principalId);

        Integer effectiveFileInfoId = fileInfoId;
        Integer effectiveDetailsId = initialFileDetailsId;
        if (!DocControlContent.isMissing(upload)) {
            String safeName = buildUploadFileName(code, "Rev-01", uploadFileName);
            DocControlDocumentPort.StoredDocument stored = documentPort.storeNewDraft(
                    effectiveFolderId, safeName, safeContentType(uploadContentType), upload,
                    "پیش‌نویس اولیه سند کنترل‌شده " + code, principalId);
            effectiveFileInfoId = stored.fileInfoId();
            effectiveDetailsId = stored.fileDetailsId();
        } else if (fileInfoId != null) {
            documentPort.requireReadable(fileInfoId, initialFileDetailsId, principalId);
        } else if (initialFileDetailsId != null) {
            throw new InvalidDataException("a revision must be linked with its parent file");
        }

        Instant now = Instant.now(clock);
        ControlledDocument doc = new ControlledDocument();
        doc.setExternalId(UUID.randomUUID().toString());
        doc.setCode(code);
        doc.setDocumentType(type);
        doc.setTitle(title.trim());
        doc.setOwnerUnitId(ownerUnitId);
        doc.setFolderId(effectiveFolderId);
        doc.setFileInfoId(effectiveFileInfoId);
        doc.setReviewCycleMonths(Math.max(1, Math.min(effectiveReviewMonths, 120)));
        doc.setStatus("DRAFT");
        doc.setConfidentiality(conf);
        doc.setCreatedByUserId(principalId);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        documentRepository.save(doc);

        if (effectiveDetailsId != null) {
            createRevisionInternal(doc, effectiveDetailsId, "نسخه اولیه سند", principalId, now);
        }

        eventService.record(SUBJECT_TYPE, doc.getId(), "CREATE", null, "DRAFT", principalId, null,
                Map.of("code", code, "type", type));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.CREATE, principalId,
                "CREATE CONTROLLED DOCUMENT", "Create controlled document " + code);
        return toDto(doc, orgUnitService.mapAll(), principalId);
    }

    /**
     * Registers a pre-coded legacy controlled document directly into {@code ACTIVE} / {@code EFFECTIVE}
     * status (bypassing the review loop), storing its file in the owner unit's hierarchical DMS folder
     * immediately visible in DMS search and the Approved IMS Documents library.
     */
    @Transactional
    public ControlledDocumentDTO registerLegacyEffectiveDocument(String documentType, String existingCode,
                                                                 String title, int ownerUnitId,
                                                                 String revisionLabel, LocalDate effectiveFrom,
                                                                 int reviewCycleMonths, Confidentiality confidentiality,
                                                                 String fileName, String contentType, DocControlContent content,
                                                                 int principalId) {
        ControlledDocumentType docType = documentTypeService.requireActiveType(documentType);
        String type = docType.getCodePrefix().toUpperCase();
        int effectiveReviewMonths = reviewCycleMonths <= 0 ? docType.getReviewPeriodMonths() : reviewCycleMonths;
        if (existingCode == null || existingCode.isBlank()) {
            throw new InvalidDataException("existing document code is required for legacy upload",
                    "docControl.error.requiredField");
        }
        if (title == null || title.isBlank()) {
            throw new InvalidDataException("document title is required", "docControl.error.requiredField");
        }
        if (DocControlContent.isMissing(content) || fileName == null || fileName.isBlank()) {
            throw new InvalidDataException("document file is required for legacy upload",
                    "docControl.document.error.fileRequired");
        }
        String code = existingCode.trim().toUpperCase();
        if (documentRepository.findByCodeIgnoreCase(code).isPresent()) {
            throw new DuplicateResourceException("controlled document code already exists: " + code);
        }
        orgUnitService.requireById(ownerUnitId);
        Confidentiality conf = confidentiality != null ? confidentiality : Confidentiality.ORDINARY;
        scopeService.requireWrite(principalId, ownerUnitId, conf, false, "legacy controlled document " + code);
        requireNotInFuture(effectiveFrom);

        int effectiveFolderId = resolveUnitDmsFolderId(ownerUnitId, principalId);
        String cleanRevLabel = (revisionLabel != null && !revisionLabel.isBlank()) ? revisionLabel.trim() : "Rev-01";
        String safeName = buildUploadFileName(code, cleanRevLabel, fileName);
        DocControlDocumentPort.StoredDocument stored = documentPort.storeUploadedFile(
                effectiveFolderId, safeName, safeContentType(contentType), content,
                "بارگذاری مستقیم سند کدگذاری‌شده " + code + " (" + cleanRevLabel + ")", principalId);

        Instant now = Instant.now(clock);
        LocalDate effDate = effectiveFrom != null ? effectiveFrom : LocalDate.ofInstant(now, clock.getZone());
        int cycleMonths = Math.max(1, Math.min(effectiveReviewMonths, 120));

        ControlledDocument doc = new ControlledDocument();
        doc.setExternalId(UUID.randomUUID().toString());
        doc.setCode(code);
        doc.setDocumentType(type);
        doc.setTitle(title.trim());
        doc.setOwnerUnitId(ownerUnitId);
        doc.setFolderId(effectiveFolderId);
        doc.setFileInfoId(stored.fileInfoId());
        doc.setReviewCycleMonths(cycleMonths);
        doc.setNextReviewDate(effDate.plusMonths(cycleMonths));
        doc.setStatus("ACTIVE");
        doc.setConfidentiality(conf);
        doc.setCreatedByUserId(principalId);
        doc.setCreatedAt(now);
        doc.setUpdatedAt(now);
        documentRepository.save(doc);

        ControlledDocumentRevision rev = new ControlledDocumentRevision();
        rev.setExternalId(UUID.randomUUID().toString());
        rev.setDocumentId(doc.getId());
        rev.setRevisionNumber(numberIn(cleanRevLabel));
        rev.setRevisionLabel(cleanRevLabel);
        rev.setFileDetailsId(stored.fileDetailsId());
        rev.setReviewCycle(1);
        rev.setApprovalMode("SEQUENTIAL");
        rev.setChangeSummary("بارگذاری مستقیم سند کدگذاری‌شده قبلی");
        rev.setStatus("EFFECTIVE");
        rev.setEffectiveFrom(effDate);
        rev.setApprovedByUserId(principalId);
        rev.setApprovedAt(now);
        rev.setPublishedByUserId(principalId);
        rev.setPublishedAt(now);
        rev.setCreatedByUserId(principalId);
        rev.setCreatedAt(now);
        revisionRepository.save(rev);

        eventService.record(SUBJECT_TYPE, doc.getId(), "REGISTER_LEGACY_EFFECTIVE", null, "ACTIVE", principalId,
                "بارگذاری مستقیم سند کدگذاری‌شده " + code,
                Map.of("code", code, "revision", cleanRevLabel, "effectiveFrom", effDate.toString(), "file", stored.fileName()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.CREATE, principalId,
                "REGISTER LEGACY EFFECTIVE DOCUMENT", "Register legacy effective document " + code + " (" + cleanRevLabel + ")");
        return toDto(doc, orgUnitService.mapAll(), principalId);
    }

    /** The number a legacy label carries ("Rev-05" is 5), so that the next revision is counted on from it; 1 when unclear. */
    private static int numberIn(String label) {
        var matcher = LABEL_NUMBER.matcher(label);
        return matcher.matches() ? Math.max(1, Integer.parseInt(matcher.group(1))) : 1;
    }

    /** A revision is in force from the moment it is published: a date still to come would only claim otherwise. */
    private void requireNotInFuture(LocalDate effectiveFrom) {
        if (effectiveFrom != null && effectiveFrom.isAfter(LocalDate.ofInstant(Instant.now(clock), clock.getZone()))) {
            throw new InvalidDataException("effective date is in the future", "docControl.error.futureEffectiveDate");
        }
    }

    @Transactional
    public RevisionDTO addRevision(String docExternalId, Integer fileDetailsId, String changeSummary, int principalId) {
        return addRevisionInternal(docExternalId, fileDetailsId, null, null, null, changeSummary, principalId);
    }

    /** Adds a new {@code DRAFT} revision with a directly uploaded file stored in the unit's DMS folder (hidden while DRAFT). */
    @Transactional
    public RevisionDTO addRevisionWithUpload(String docExternalId, String fileName, String contentType,
                                             DocControlContent content, String changeSummary, int principalId) {
        return addRevisionInternal(docExternalId, null, fileName, contentType, content, changeSummary, principalId);
    }

    private RevisionDTO addRevisionInternal(String docExternalId, Integer fileDetailsId,
                                            String uploadFileName, String uploadContentType, DocControlContent upload,
                                            String changeSummary, int principalId) {
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        requireRevisionAuthor(doc, principalId);
        scopeService.requireWrite(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(),
                doc.getCreatedByUserId().equals(principalId), "controlled document " + doc.getCode());
        if ("OBSOLETE".equals(doc.getStatus())) {
            throw new BusinessException("cannot add a revision to an obsolete document");
        }
        List<ControlledDocumentRevision> existing = revisionRepository.findByDocumentIdOrderByRevisionNumberDesc(doc.getId());
        requireFinalRevision(existing);
        int nextNum = existing.isEmpty() ? 1 : existing.get(0).getRevisionNumber() + 1;
        String nextLabel = String.format("Rev-%02d", nextNum);

        Integer effectiveDetailsId = fileDetailsId;
        if (!DocControlContent.isMissing(upload)) {
            int folderId = resolveUnitDmsFolderId(doc.getOwnerUnitId(), principalId);
            doc.setFolderId(folderId);
            String safeName = buildUploadFileName(doc.getCode(), nextLabel, uploadFileName);
            DocControlDocumentPort.StoredDocument stored = documentPort.storeNewDraft(
                    folderId, safeName, safeContentType(uploadContentType), upload,
                    "پیش‌نویس بازنگری " + nextLabel + " سند " + doc.getCode(), principalId);
            effectiveDetailsId = stored.fileDetailsId();
            if (doc.getFileInfoId() == null) {
                doc.setFileInfoId(stored.fileInfoId());
            }
        } else if (fileDetailsId != null) {
            DocControlDocumentPort.DocumentRef ref = documentPort.resolveForViewer(null, fileDetailsId, principalId);
            if (!ref.accessible() || ref.fileInfoId() == null) {
                throw new InvalidDataException("selected DMS file revision is not readable: id=" + fileDetailsId);
            }
            if (doc.getFileInfoId() == null) {
                doc.setFileInfoId(ref.fileInfoId());
            }
        }
        Instant now = Instant.now(clock);
        ControlledDocumentRevision rev = createRevisionInternal(doc, effectiveDetailsId, changeSummary, principalId, now);
        eventService.record(SUBJECT_TYPE, doc.getId(), "ADD_REVISION", doc.getStatus(), doc.getStatus(),
                principalId, changeSummary, Map.of("revision", rev.getRevisionLabel()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "ADD CONTROLLED DOCUMENT REVISION", "Add " + rev.getRevisionLabel() + " to " + doc.getCode());
        return new RevisionDTO(rev.getId(), rev.getExternalId(), rev.getRevisionNumber(), rev.getRevisionLabel(),
                rev.getChangeSummary(), rev.getStatus(), rev.getReviewCycle(), rev.getApprovalMode(), rev.getReturnedReason(),
                rev.getEffectiveFrom(), rev.getSupersededAt(),
                null, null, null, null,
                documentPort.resolveControlledForViewer(null, rev.getFileDetailsId(), principalId),
                null, List.of(), false, false, true, rev.getCreatedAt(),
                identityPort.requireUser(principalId).displayLabel(), true);
    }

    /** Updates the attached DMS file revision and/or summary while a controlled document revision is in {@code DRAFT}. */
    @Transactional
    public void updateDraftRevision(String docExternalId, String revExternalId,
                                    Integer fileDetailsId, String changeSummary, int principalId) {
        updateDraftRevisionInternal(docExternalId, revExternalId, null, fileDetailsId,
                null, null, null, changeSummary, principalId);
    }

    /**
     * Updates a {@code DRAFT} revision (title, change summary, and/or replacing its file with a newly
     * uploaded file). When replacing the draft file, the previous draft-only file is moved to the
     * Recycle Bin and replaced cleanly while recording full history in {@code doc_control_record_event} and
     * {@code action_history}.
     */
    @Transactional
    public void updateDraftRevisionWithUpload(String docExternalId, String revExternalId,
                                              String newTitle, String fileName, String contentType,
                                              DocControlContent content, String changeSummary, int principalId) {
        updateDraftRevisionInternal(docExternalId, revExternalId, newTitle, null,
                fileName, contentType, content, changeSummary, principalId);
    }

    private void updateDraftRevisionInternal(String docExternalId, String revExternalId,
                                             String newTitle, Integer fileDetailsId,
                                             String uploadFileName, String uploadContentType, DocControlContent upload,
                                             String changeSummary, int principalId) {
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"DRAFT".equals(rev.getStatus()) || !Objects.equals(rev.getCreatedByUserId(), principalId)) {
            throw new AccessDeniedException("Only the author can edit a DRAFT revision");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("revision", rev.getRevisionLabel());

        if (newTitle != null && !newTitle.isBlank() && !newTitle.trim().equals(doc.getTitle())) {
            // The title is the document's, not the draft's: once one is in force, a draft's author alone may not rename it.
            if ("ACTIVE".equals(doc.getStatus()) && !isImsDocumentCoordinator(principalId)) {
                throw new InvalidDataException("title of an effective document", "docControl.error.titleInForce");
            }
            payload.put("oldTitle", doc.getTitle());
            payload.put("newTitle", newTitle.trim());
            doc.setTitle(newTitle.trim());
            doc.setUpdatedAt(Instant.now(clock));
        }

        if (!DocControlContent.isMissing(upload)) {
            Integer oldDetailsId = rev.getFileDetailsId();
            Integer oldFileInfoId = null;
            if (oldDetailsId != null) {
                DocControlDocumentPort.DocumentRef oldRef = documentPort.resolveControlledForViewer(null, oldDetailsId, principalId);
                oldFileInfoId = oldRef.fileInfoId();
                if (oldRef.fileName() != null) {
                    payload.put("replacedFile", oldRef.fileName());
                }
            }

            // Release only this draft's references in the current transaction. The adapter checks
            // all remaining IMS links before retiring the old file. A failed upload rolls this back.
            if (oldFileInfoId != null) {
                rev.setFileDetailsId(null);
                if (Objects.equals(doc.getFileInfoId(), oldFileInfoId)) {
                    doc.setFileInfoId(null);
                }
                if (doc.getFolderId() != null) {
                    documentPort.retireDraft(doc.getFolderId(), doc.getCode() + "-" + rev.getRevisionLabel(),
                            oldDetailsId, principalId);
                }
            }

            int folderId = resolveUnitDmsFolderId(doc.getOwnerUnitId(), principalId);
            doc.setFolderId(folderId);
            String safeName = buildUploadFileName(doc.getCode(), rev.getRevisionLabel(), uploadFileName);
            DocControlDocumentPort.StoredDocument stored = documentPort.storeNewDraft(
                    folderId, safeName, safeContentType(uploadContentType), upload,
                    "جایگزینی فایل پیش‌نویس " + doc.getCode() + " (" + rev.getRevisionLabel() + ")", principalId);
            rev.setFileDetailsId(stored.fileDetailsId());
            if (doc.getFileInfoId() == null) {
                doc.setFileInfoId(stored.fileInfoId());
            }
            rev.setSignedFileInfoId(null);
            rev.setSignedFileDetailsId(null);
            payload.put("newFile", stored.fileName());
        } else if (fileDetailsId != null) {
            DocControlDocumentPort.DocumentRef ref = documentPort.resolveForViewer(null, fileDetailsId, principalId);
            if (!ref.accessible() || ref.fileInfoId() == null) {
                throw new InvalidDataException("selected DMS file revision is not readable: id=" + fileDetailsId);
            }
            rev.setFileDetailsId(fileDetailsId);
            rev.setSignedFileInfoId(null);
            rev.setSignedFileDetailsId(null);
            payload.put("newFileDetailsId", fileDetailsId);
        }

        if (changeSummary != null && !changeSummary.isBlank()) {
            payload.put("oldSummary", rev.getChangeSummary() != null ? rev.getChangeSummary() : "");
            rev.setChangeSummary(changeSummary.trim());
        }

        String currentStatus = rev.getStatus();
        eventService.record(SUBJECT_TYPE, doc.getId(), "UPDATE_DRAFT_REVISION", currentStatus, currentStatus,
                principalId, changeSummary, payload);
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE DRAFT REVISION", "Update draft " + doc.getCode() + " " + rev.getRevisionLabel());
    }

    /**
     * Gives a {@code DRAFT} to another author - whoever has left can no longer correct theirs. A coordinator does it;
     * the new author must be able to finish it: an enabled account, the permission to draft, and access to the document.
     */
    @Transactional
    public void handOverDraft(String docExternalId, String revExternalId, int toUserId, String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to hand a draft over", "docControl.error.reasonRequired");
        }
        requireCoordinator(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        scopeService.requireRead(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(), true,
                "controlled document " + doc.getCode());
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"DRAFT".equals(rev.getStatus())) {
            throw new InvalidDataException("only a DRAFT is handed over", "docControl.error.handOver.notDraft");
        }
        int fromUserId = rev.getCreatedByUserId();
        if (fromUserId == toUserId) {
            throw new InvalidDataException("already the author, userId=" + toUserId, "docControl.error.handOver.sameAuthor");
        }
        DocControlIdentityPort.UserSummary to = identityPort.requireUser(toUserId);
        if (!to.enabled()) {
            throw new InvalidDataException("inactive account, userId=" + toUserId, "docControl.error.handOver.inactive");
        }
        if (!identityPort.hasAuthority(toUserId, "DOC_CONTROL_SUBMIT_DRAFT")
                && !identityPort.hasAuthority(toUserId, "DOC_CONTROL_DOCUMENT_MANAGE")) {
            throw new InvalidDataException("may not draft, userId=" + toUserId, "docControl.error.handOver.mayNotDraft");
        }
        if (!scopeService.canRead(toUserId, doc.getOwnerUnitId(), doc.getConfidentiality(), isParticipant(doc, toUserId))) {
            throw new InvalidDataException("no access to the document, userId=" + toUserId, "docControl.error.handOver.noAccess");
        }
        rev.setCreatedByUserId(toUserId);

        String cleanReason = reason.trim();
        eventService.record(SUBJECT_TYPE, doc.getId(), "HAND_OVER_DRAFT", "DRAFT", "DRAFT", principalId, cleanReason,
                Map.of("revision", rev.getRevisionLabel(), "fromUserId", fromUserId, "toUserId", toUserId));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "HAND OVER DRAFT", "Hand " + doc.getCode() + " " + rev.getRevisionLabel()
                        + " over from user=" + fromUserId + " to user=" + toUserId);

        String link = "/document-control/documents/" + doc.getExternalId();
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_DRAFT_REVISION,
                false, cleanReason, principalId);
        notificationService.retireRequestsStartingWith(SUBJECT_TYPE, doc.getId(), NotificationKind.SYSTEM, inactiveAuthorKey(rev));
        String title = messages.get("docControl.notify.draftHandedOver.title", doc.getCode(), rev.getRevisionLabel());
        workTaskService.createTask(SUBJECT_TYPE, doc.getId(), doc.getOwnerUnitId(), TASK_KIND_DRAFT_REVISION, title,
                rev.getReturnedReason() != null ? rev.getReturnedReason() : cleanReason,
                toUserId, null, WorkTaskPriority.HIGH, null, link, false, principalId);
        if (toUserId != principalId) {
            notificationService.notifyUser(toUserId, NotificationKind.TASK_ASSIGNED, title, cleanReason,
                    SUBJECT_TYPE, doc.getId(), link, null);
        }
        if (fromUserId != principalId && identityPort.requireUser(fromUserId).enabled() && isCleared(doc, fromUserId)) {
            notificationService.notifyUser(fromUserId, NotificationKind.SYSTEM,
                    messages.get("docControl.notify.draftTakenOver.title", doc.getCode(), rev.getRevisionLabel(), to.displayLabel()),
                    cleanReason, SUBJECT_TYPE, doc.getId(), link, null);
        }
    }

    /**
     * Author hands off a finished {@code DRAFT} revision to the IMS manager ({@code PENDING_CONTROL_CHECK}).
     * The IMS manager can then either return it to {@code DRAFT} with feedback for editing, or launch
     * the multi-stage approval workflow ({@code IN_REVIEW}).
     */
    @Transactional
    public void sendDraftToImsCheck(String docExternalId, String revExternalId, String note, int principalId) {
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        scopeService.requireRead(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(),
                isParticipant(doc, principalId), "controlled document " + doc.getCode());
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"DRAFT".equals(rev.getStatus())) {
            throw new BusinessException("only DRAFT revisions can be sent for IMS check");
        }
        if (!Objects.equals(rev.getCreatedByUserId(), principalId) && !identityPort.isAdmin(principalId)) {
            throw new AccessDeniedException("only the draft author or an IMS manager may send this draft for IMS check");
        }
        String cleanNote = (note != null && !note.isBlank()) ? note.trim() : null;
        requirePreviousPublication(doc);
        rev.setStatus("PENDING_CONTROL_CHECK");
        rev.setReturnedReason(null);
        revisionRepository.saveAndFlush(rev);

        eventService.record(SUBJECT_TYPE, doc.getId(), "SEND_TO_CONTROL_CHECK", "DRAFT", "PENDING_CONTROL_CHECK",
                principalId, cleanNote, Map.of("revision", rev.getRevisionLabel()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "SEND DRAFT TO IMS CHECK", "Send " + doc.getCode() + " " + rev.getRevisionLabel() + " to PENDING_CONTROL_CHECK");

        // Close any author returned-draft task and stale IMS-check tasks, then enqueue for ALL active IMS managers.
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_DRAFT_REVISION,
                true, "پیش‌نویس اصلاح و به مسئول IMS ارسال شد", principalId);
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_CONTROL_CHECK,
                false, "ارسال مجدد پیش‌نویس برای بررسی مسئول IMS", principalId);

        Set<Integer> coordinators = findAllImsDocumentManagers(doc);
        String link = "/document-control/documents/" + doc.getExternalId();
        String taskTitle = "بررسی و به گردش انداختن سند " + doc.getCode() + " (" + rev.getRevisionLabel() + ")";
        String taskDesc = cleanNote != null ? cleanNote : doc.getTitle();
        for (int uid : coordinators) {
            workTaskService.createTask(SUBJECT_TYPE, doc.getId(), doc.getOwnerUnitId(), TASK_KIND_CONTROL_CHECK,
                    taskTitle, taskDesc, uid, null, WorkTaskPriority.HIGH, null, link, false, principalId);
            if (uid != principalId || coordinators.size() == 1) {
                notificationService.notifyUser(uid, NotificationKind.DOCUMENT_REVIEW_REQUESTED,
                        "درخواست بررسی و به گردش انداختن سند: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                        taskDesc, SUBJECT_TYPE, doc.getId(), link, null);
            }
        }
        if (coordinators.isEmpty()) {
            notifyAdministrators(doc, NotificationKind.DOCUMENT_REVIEW_REQUESTED,
                    "docControl.notify.noManager.title", "docControl.notify.noManager.body", rev, principalId);
        }
    }

    /** Nobody holds the permission this step waits for: the administrators, who may act on it, are told instead. */
    private void notifyAdministrators(ControlledDocument doc, NotificationKind kind, String titleCode,
                                      String bodyCode, ControlledDocumentRevision rev, int actorId) {
        for (int uid : identityPort.findActiveAdministratorIds()) {
            if (uid != actorId) {
                notificationService.notifyUser(uid, kind, messages.get(titleCode, doc.getCode(), rev.getRevisionLabel()),
                        messages.get(bodyCode), SUBJECT_TYPE, doc.getId(), "/document-control/documents/" + doc.getExternalId(), null);
            }
        }
    }

    private Set<Integer> findAllImsDocumentManagers(ControlledDocument doc) {
        Set<Integer> managers = new HashSet<>();
        managers.addAll(identityPort.findActiveUserIdsWithAuthority("DOC_CONTROL_DOCUMENT_MANAGE"));
        managers.addAll(identityPort.findActiveUserIdsWithAuthority("DOC_CONTROL_DOCUMENT_PUBLISH"));
        // Only those cleared for it: its code, its title and the notes on it are what the level keeps (issue 153).
        managers.removeIf(userId -> !isCleared(doc, userId));
        return managers;
    }

    private Set<Integer> findAllImsPublishers(ControlledDocument doc) {
        Set<Integer> publishers = new HashSet<>(identityPort.findActiveUserIdsWithAuthority("DOC_CONTROL_DOCUMENT_PUBLISH"));
        publishers.removeIf(userId -> !isCleared(doc, userId));
        return publishers;
    }

    private void requireCoordinator(int userId) {
        if (!isImsDocumentCoordinator(userId)) {
            throw new AccessDeniedException("Document coordination permission required");
        }
    }

    private void requirePublisher(int userId) {
        if (!identityPort.hasAuthority(userId, "DOC_CONTROL_DOCUMENT_PUBLISH")) {
            throw new AccessDeniedException("Document publication permission required");
        }
    }

    private boolean isImsDocumentCoordinator(int userId) {
        return isDocumentCoordinator(identityPort, userId);
    }

    /** Who manages or publishes documents has a part in every one of them. */
    static boolean isDocumentCoordinator(DocControlIdentityPort identityPort, int userId) {
        return identityPort.isAdmin(userId)
                || identityPort.hasAuthority(userId, "DOC_CONTROL_DOCUMENT_MANAGE")
                || identityPort.hasAuthority(userId, "DOC_CONTROL_DOCUMENT_PUBLISH");
    }

    @Transactional
    public void submitRevisionForReview(String docExternalId, String revExternalId, int principalId) {
        submitRevisionForReview(docExternalId, revExternalId, "SEQUENTIAL", List.of(), principalId);
    }

    /**
     * Moves a {@code DRAFT} revision into {@code IN_REVIEW} in {@code SEQUENTIAL} mode.
     */
    @Transactional
    public void submitRevisionForReview(String docExternalId, String revExternalId,
                                        List<ApproverSpec> approvers, int principalId) {
        submitRevisionForReview(docExternalId, revExternalId, "SEQUENTIAL", approvers, principalId);
    }

    /**
     * Moves a {@code DRAFT} revision into {@code IN_REVIEW} with configurable stage progression:
     * <ul>
     *   <li>{@code SEQUENTIAL}: only Stage 1 (the lowest stage number) activates immediately as
     *       {@code PENDING} (appearing in those approvers' inboxes); higher stages start as
     *       {@code WAITING} and activate only when the prior stage completes.</li>
     *   <li>{@code PARALLEL}: all stages activate immediately as {@code PENDING}.</li>
     *   <li>Per-stage {@code stageRule}: {@code ALL} requires every active approver in the stage to
     *       approve; {@code ANY} advances the stage as soon as any one approver approves (marking
     *       remaining pending peers in that stage {@code SKIPPED} and cancelling their tasks).</li>
     * </ul>
     */
    @Transactional
    public void submitRevisionForReview(String docExternalId, String revExternalId, String approvalMode,
                                        List<ApproverSpec> approvers, int principalId) {
        requireCoordinator(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"PENDING_CONTROL_CHECK".equals(rev.getStatus())) {
            throw new BusinessException("only PENDING_CONTROL_CHECK revisions can be submitted for review — send draft to IMS manager first");
        }
        List<ApproverSpec> validSpecs = new ArrayList<>();
        if (approvers != null) {
            for (ApproverSpec spec : approvers) {
                if (spec != null && spec.approverUserId() > 0) {
                    int stage = Math.max(1, spec.stageNumber());
                    String rule = "ANY".equalsIgnoreCase(spec.stageRule()) ? "ANY" : "ALL";
                    validSpecs.add(new ApproverSpec(spec.approverUserId(), spec.roleLabel(), stage, rule));
                }
            }
        }
        if (validSpecs.isEmpty() && !identityPort.isAdmin(principalId)) {
            throw new InvalidDataException("A reviewer is required", "docControl.error.reviewerRequired");
        }
        Map<Integer, String> stageRules = new LinkedHashMap<>();
        Map<Integer, Set<Integer>> stageMembers = new LinkedHashMap<>();
        for (ApproverSpec spec : validSpecs) {
            String rule = stageRules.putIfAbsent(spec.stageNumber(), spec.stageRule());
            if ((rule != null && !rule.equals(spec.stageRule()))
                    || !stageMembers.computeIfAbsent(spec.stageNumber(), ignored -> new HashSet<>()).add(spec.approverUserId())) {
                throw new InvalidDataException("Inconsistent approval stage", "docControl.error.invalidStage");
            }
        }
        validSpecs.sort(Comparator.comparingInt(ApproverSpec::stageNumber));
        int minStage = validSpecs.stream().mapToInt(ApproverSpec::stageNumber).min().orElse(1);

        String fromStatus = rev.getStatus();
        String normalizedMode = "PARALLEL".equalsIgnoreCase(approvalMode) ? "PARALLEL" : "SEQUENTIAL";
        List<ControlledDocumentApprovalStep> priorSteps =
                approvalStepRepository.findByRevisionIdOrderByReviewCycleDescStepOrderAscIdAsc(rev.getId());
        if (!priorSteps.isEmpty()) {
            rev.setReviewCycle(rev.getReviewCycle() + 1);
        }
        rev.setApprovalMode(normalizedMode);
        rev.setReturnedReason(null);
        rev.setStatus("IN_REVIEW");
        revisionRepository.saveAndFlush(rev);

        // Close pooled IMS-check tasks for all IMS managers now that one manager launched the review cycle.
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_CONTROL_CHECK,
                true, "سند به چرخه تأیید (IN_REVIEW) ارسال شد", principalId);

        Instant now = Instant.now(clock);
        int order = 1;
        for (ApproverSpec spec : validSpecs) {
            boolean activateNow = "PARALLEL".equals(normalizedMode) || spec.stageNumber() == minStage;
            createApprovalStepInternal(doc, rev, order++, spec.stageNumber(), spec.stageRule(),
                    spec.approverUserId(), spec.roleLabel(), activateNow, principalId, now);
        }

        eventService.record(SUBJECT_TYPE, doc.getId(), "SUBMIT_REVISION", fromStatus, "IN_REVIEW",
                principalId, null, Map.of(
                        "revision", rev.getRevisionLabel(),
                        "reviewCycle", rev.getReviewCycle(),
                        "approvalMode", normalizedMode,
                        "approverCount", validSpecs.size()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "SUBMIT REVISION FOR REVIEW", "Submit " + doc.getCode() + " " + rev.getRevisionLabel()
                        + " (cycle " + rev.getReviewCycle() + ", mode=" + normalizedMode + ", approvers=" + validSpecs.size() + ")");
    }

    /** Adds a new approver step mid-cycle while the revision is in {@code IN_REVIEW}. */
    @Transactional
    public ApprovalStepDTO addApproverStep(String docExternalId, String revExternalId,
                                           int approverUserId, String roleLabel, int principalId) {
        return addApproverStep(docExternalId, revExternalId, approverUserId, roleLabel, 1, "ALL", principalId);
    }

    @Transactional
    public ApprovalStepDTO addApproverStep(String docExternalId, String revExternalId,
                                           int approverUserId, String roleLabel,
                                           int stageNumber, String stageRule, int principalId) {
        requireCoordinator(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus())) {
            throw new BusinessException("approvers can only be added while revision is IN_REVIEW");
        }
        int cleanStage = Math.max(1, stageNumber);
        String cleanRule = "ANY".equalsIgnoreCase(stageRule) ? "ANY" : "ALL";
        List<ControlledDocumentApprovalStep> currentSteps =
                approvalStepRepository.findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle());
        requireConsistentMember(currentSteps, cleanStage, cleanRule, approverUserId);
        int nextOrder = currentSteps.stream().mapToInt(ControlledDocumentApprovalStep::getStepOrder).max().orElse(0) + 1;

        boolean activateNow = "PARALLEL".equals(rev.getApprovalMode());
        if (!activateNow) {
            int activePendingStage = currentSteps.stream()
                    .filter(s -> "PENDING".equals(s.getStatus()) || "RETURNED".equals(s.getStatus()))
                    .mapToInt(ControlledDocumentApprovalStep::getStageNumber)
                    .min()
                    .orElse(cleanStage);
            activateNow = cleanStage <= activePendingStage;
        }

        Instant now = Instant.now(clock);
        ControlledDocumentApprovalStep step = createApprovalStepInternal(doc, rev, nextOrder, cleanStage, cleanRule,
                approverUserId, roleLabel, activateNow, principalId, now);

        eventService.record(SUBJECT_TYPE, doc.getId(), "ADD_APPROVER", "IN_REVIEW", "IN_REVIEW",
                principalId, step.getRoleLabel(), Map.of(
                        "revision", rev.getRevisionLabel(),
                        "approverUserId", approverUserId,
                        "stageNumber", cleanStage,
                        "stageRule", cleanRule));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "ADD DOCUMENT APPROVER", "Add approver user=" + approverUserId + " (stage " + cleanStage + ") to " + doc.getCode() + " " + rev.getRevisionLabel());

        Map<Integer, DocControlIdentityPort.UserSummary> users = identityPort.findUsersById(List.of(approverUserId));
        return new ApprovalStepDTO(step.getId(), step.getExternalId(), step.getReviewCycle(), step.getStepOrder(),
                step.getStageNumber(), step.getStageRule(), step.getRoleLabel(),
                step.getApproverUserId(), nameOf(users, approverUserId), step.getStatus(),
                null, null, null, null, null,
                "PENDING".equals(step.getStatus()) && (approverUserId == principalId || identityPort.isAdmin(principalId)));
    }

    /**
     * Replaces a pending, waiting, or returned approver mid-cycle (e.g., when an employee leaves or
     * is on leave), preserving the original step as {@code REPLACED} in the audit trail and creating
     * a fresh step in the same stage for the replacement.
     */
    @Transactional
    public ApprovalStepDTO replaceApproverStep(String docExternalId, String revExternalId, String stepExternalId,
                                               int newApproverUserId, String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to replace an approver", "docControl.error.reasonRequired");
        }
        requireCoordinator(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus())) {
            throw new BusinessException("approvers can only be replaced while revision is IN_REVIEW");
        }
        ControlledDocumentApprovalStep oldStep = requireApprovalStep(rev, stepExternalId);
        requireCurrentCycle(rev, oldStep);
        if (!"PENDING".equals(oldStep.getStatus()) && !"WAITING".equals(oldStep.getStatus()) && !"RETURNED".equals(oldStep.getStatus())) {
            throw new BusinessException("only PENDING, WAITING, or RETURNED approval steps can be replaced");
        }
        if (oldStep.getApproverUserId().equals(newApproverUserId)) {
            throw new InvalidDataException("replacement approver must be a different user", "docControl.document.error.sameApprover");
        }

        var currentSteps = approvalStepRepository.findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(
                rev.getId(), rev.getReviewCycle());
        requireConsistentMember(currentSteps, oldStep.getStageNumber(), oldStep.getStageRule(), newApproverUserId);
        boolean resolvingReturn = "RETURNED".equals(oldStep.getStatus());
        boolean activateReplacement = !"WAITING".equals(oldStep.getStatus());
        Instant now = Instant.now(clock);
        oldStep.setStatus("REPLACED");
        oldStep.setReplacedByUserId(newApproverUserId);
        notificationService.retireRequests(List.of("doc-approval:" + oldStep.getExternalId()));
        oldStep.setChangeReason(reason.trim());
        oldStep.setDecidedAt(now);
        oldStep.setDecidedByUserId(principalId);
        oldStep.setUpdatedAt(now);
        if (oldStep.getWorkTaskId() != null) {
            workTaskService.cancelExternally(oldStep.getWorkTaskId(), "جایگزینی تأییدکننده: " + reason.trim(), principalId);
        }

        ControlledDocumentApprovalStep replacement = createApprovalStepInternal(
                doc, rev, oldStep.getStepOrder(), oldStep.getStageNumber(), oldStep.getStageRule(),
                newApproverUserId, oldStep.getRoleLabel(), activateReplacement, principalId, now);

        if (resolvingReturn) closeResolvedReturn(doc, rev, currentSteps, principalId);
        eventService.record(SUBJECT_TYPE, doc.getId(), "REPLACE_APPROVER", "IN_REVIEW", "IN_REVIEW",
                principalId, reason.trim(), Map.of(
                        "revision", rev.getRevisionLabel(),
                        "fromUserId", oldStep.getApproverUserId(),
                        "toUserId", newApproverUserId,
                        "stageNumber", oldStep.getStageNumber()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "REPLACE DOCUMENT APPROVER", "Replace approver " + oldStep.getApproverUserId()
                        + " with " + newApproverUserId + " on " + doc.getCode() + " " + rev.getRevisionLabel());

        Map<Integer, DocControlIdentityPort.UserSummary> users = identityPort.findUsersById(List.of(newApproverUserId));
        return new ApprovalStepDTO(replacement.getId(), replacement.getExternalId(), replacement.getReviewCycle(),
                replacement.getStepOrder(), replacement.getStageNumber(), replacement.getStageRule(),
                replacement.getRoleLabel(), replacement.getApproverUserId(),
                nameOf(users, newApproverUserId), replacement.getStatus(), null, null, null, null, null,
                activateReplacement && (newApproverUserId == principalId || identityPort.isAdmin(principalId)));
    }

    /**
     * Removes a pending, waiting, or returned approver step mid-cycle (marking it {@code REMOVED} with reason).
     * Advances to the next stage (or {@code APPROVED}) if the current stage is now complete.
     */
    @Transactional
    public void removeApproverStep(String docExternalId, String revExternalId, String stepExternalId,
                                   String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to remove an approver", "docControl.error.reasonRequired");
        }
        requireCoordinator(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus())) {
            throw new BusinessException("approvers can only be removed while revision is IN_REVIEW");
        }
        ControlledDocumentApprovalStep step = requireApprovalStep(rev, stepExternalId);
        requireCurrentCycle(rev, step);
        if (!"PENDING".equals(step.getStatus()) && !"WAITING".equals(step.getStatus()) && !"RETURNED".equals(step.getStatus())) {
            throw new BusinessException("only PENDING, WAITING, or RETURNED approval steps can be removed");
        }
        boolean lastOne = approvalStepRepository.findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(
                        rev.getId(), rev.getReviewCycle()).stream()
                .noneMatch(other -> !other.getId().equals(step.getId())
                        && Set.of("PENDING", "WAITING", "RETURNED", "APPROVED").contains(other.getStatus()));
        if (lastOne) {
            // The revision would stay in review with nothing in anybody's inbox: replace them, or return it to draft.
            throw new InvalidDataException("the last approver cannot be removed", "docControl.error.lastApprover");
        }

        Instant now = Instant.now(clock);
        boolean resolvingReturn = "RETURNED".equals(step.getStatus());
        step.setStatus("REMOVED");
        notificationService.retireRequests(List.of("doc-approval:" + step.getExternalId()));
        step.setChangeReason(reason.trim());
        step.setDecidedAt(now);
        step.setDecidedByUserId(principalId);
        step.setUpdatedAt(now);
        if (step.getWorkTaskId() != null) {
            workTaskService.cancelExternally(step.getWorkTaskId(), "حذف از چرخه تأیید: " + reason.trim(), principalId);
        }

        if (resolvingReturn) {
            closeResolvedReturn(doc, rev, approvalStepRepository.findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(
                    rev.getId(), rev.getReviewCycle()), principalId);
        }
        eventService.record(SUBJECT_TYPE, doc.getId(), "REMOVE_APPROVER", "IN_REVIEW", "IN_REVIEW",
                principalId, reason.trim(), Map.of("revision", rev.getRevisionLabel(), "approverUserId", step.getApproverUserId()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "REMOVE DOCUMENT APPROVER", "Remove approver " + step.getApproverUserId()
                        + " from " + doc.getCode() + " " + rev.getRevisionLabel());

        advanceStagesOrApprove(doc, rev, step.getStageNumber(), principalId, now);
    }

    /**
     * Records an assigned approver's decision ({@code approved=true} to approve, or {@code false}
     * to return with mandatory feedback to {@code IN_REVIEW}).
     */
    @Transactional
    public void decideApprovalStep(String docExternalId, String revExternalId, String stepExternalId,
                                   boolean approved, String comment, int principalId) {
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus())) {
            throw new BusinessException("approval decisions are only accepted while revision is IN_REVIEW");
        }
        ControlledDocumentApprovalStep step = requireApprovalStep(rev, stepExternalId);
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
                    "docControl.error.reasonRequired");
        }

        Instant now = Instant.now(clock);
        String cleanComment = comment != null && !comment.isBlank() ? comment.trim() : null;
        notificationService.markLinkRead(principalId, "/document-control/documents/" + doc.getExternalId());
        if (!step.getApproverUserId().equals(principalId)) {
            // An administrator decided in their place: what the approver was asked for is no longer theirs to do.
            notificationService.retireRequests(List.of("doc-approval:" + step.getExternalId()));
        }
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
                    principalId, cleanComment, Map.of(
                            "revision", rev.getRevisionLabel(),
                            "stageNumber", step.getStageNumber(),
                            "step", step.getRoleLabel()));
            auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                    "APPROVER APPROVED DOCUMENT", "Approver user=" + principalId + " approved " + doc.getCode() + " " + rev.getRevisionLabel());

            advanceStagesOrApprove(doc, rev, step.getStageNumber(), principalId, now);
        } else {
            if (step.getWorkTaskId() != null) {
                workTaskService.cancelExternally(step.getWorkTaskId(), "برگشت داده شد: " + cleanComment, principalId);
            }
            if ("ANY".equals(step.getStageRule())) {
                advanceStagesOrApprove(doc, rev, step.getStageNumber(), principalId, now);
            }
            rev.setReturnedReason(cleanComment);
            eventService.record(SUBJECT_TYPE, doc.getId(), "APPROVER_RETURNED", "IN_REVIEW", "IN_REVIEW",
                    principalId, cleanComment, Map.of(
                            "revision", rev.getRevisionLabel(),
                            "stageNumber", step.getStageNumber(),
                            "step", step.getRoleLabel()));
            auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                    "APPROVER RETURNED DOCUMENT", "Approver user=" + principalId + " returned " + doc.getCode() + " " + rev.getRevisionLabel());

            // Put returned document back into all active IMS managers' inboxes so they can review or return to DRAFT.
            workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_CONTROL_CHECK,
                    false, "برگشت جدید در چرخه بررسی", principalId);
            notifyManagersAndAuthor(doc, rev, NotificationKind.DOCUMENT_RETURNED,
                    "برگشت سند برای بازبینی: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                    step.getRoleLabel() + ": " + cleanComment, principalId);
            String returnLink = "/document-control/documents/" + doc.getExternalId();
            Set<Integer> managers = findAllImsDocumentManagers(doc);
            if (managers.isEmpty()) {
                notifyAdministrators(doc, NotificationKind.DOCUMENT_RETURNED,
                        "docControl.notify.noManager.title", "docControl.notify.noManager.body", rev, principalId);
            }
            for (int uid : managers) {
                workTaskService.createTask(SUBJECT_TYPE, doc.getId(), doc.getOwnerUnitId(), TASK_KIND_CONTROL_CHECK,
                        "رسیدگی به برگشت سند " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                        step.getRoleLabel() + ": " + cleanComment, uid, null,
                        WorkTaskPriority.HIGH, null, returnLink, false, principalId);
            }
        }
    }

    /**
     * Returns a revision from {@code IN_REVIEW} (or {@code APPROVED}) back to {@code DRAFT} so the
     * author can edit/replace the document file and re-submit into a new review cycle.
     */
    @Transactional
    public void returnRevisionToDraft(String docExternalId, String revExternalId, String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to return a revision to DRAFT", "docControl.error.reasonRequired");
        }
        requireCoordinator(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"PENDING_CONTROL_CHECK".equals(rev.getStatus()) && !"IN_REVIEW".equals(rev.getStatus()) && !"APPROVED".equals(rev.getStatus())) {
            throw new BusinessException("only PENDING_CONTROL_CHECK, IN_REVIEW, or APPROVED revisions can be returned to DRAFT");
        }
        if ("APPROVED".equals(rev.getStatus())
                && revisionRepository.findByDocumentIdAndStatus(doc.getId(), "DRAFT").isPresent()) {
            throw new InvalidDataException("A successor draft already exists", "docControl.error.successorExists");
        }
        String from = rev.getStatus();
        Instant now = Instant.now(clock);
        withdrawOpenSteps(rev, RETURNED_TO_AUTHOR + reason.trim(), principalId, now);

        rev.setStatus("DRAFT");
        rev.setReturnedReason(reason.trim());
        rev.setApprovedAt(null);
        rev.setApprovedByUserId(null);
        // A copy signed for the approval just withdrawn is not this revision's any more.
        rev.setSignedFileInfoId(null);
        rev.setSignedFileDetailsId(null);

        // Close pooled IMS manager tasks now that the revision was returned to the author.
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_CONTROL_CHECK,
                true, "برگشت به پیش‌نویس: " + reason.trim(), principalId);
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_FINALIZE,
                false, "برگشت به پیش‌نویس: " + reason.trim(), principalId);

        eventService.record(SUBJECT_TYPE, doc.getId(), "RETURN_TO_DRAFT", from, "DRAFT",
                principalId, reason.trim(), Map.of("revision", rev.getRevisionLabel(), "reviewCycle", rev.getReviewCycle()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "RETURN REVISION TO DRAFT", "Return " + doc.getCode() + " " + rev.getRevisionLabel() + " to DRAFT");

        String docLink = "/document-control/documents/" + doc.getExternalId();
        if (!isCleared(doc, rev.getCreatedByUserId())) {
            // Written while cleared, and not any more: the managers are told, who can hand the draft over - not they.
            warnNotClearedAuthor(doc, rev);
            return;
        }
        workTaskService.createTask(SUBJECT_TYPE, doc.getId(), doc.getOwnerUnitId(), TASK_KIND_DRAFT_REVISION,
                "اصلاح پیش‌نویس سند " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                reason.trim(), rev.getCreatedByUserId(), null, WorkTaskPriority.HIGH, null, docLink, false, principalId);

        if (!rev.getCreatedByUserId().equals(principalId)) {
            notificationService.notifyUser(rev.getCreatedByUserId(), NotificationKind.DOCUMENT_RETURNED,
                    "برگشت سند به پیش‌نویس برای ویرایش: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                    reason.trim(), SUBJECT_TYPE, doc.getId(), docLink, null);
        }
        if (!identityPort.requireUser(rev.getCreatedByUserId()).enabled()) {
            warnInactiveAuthor(doc, rev);
        }
    }

    /** Takes the steps nobody has decided yet out of the revision's current cycle: their tasks and notifications close. */
    private void withdrawOpenSteps(ControlledDocumentRevision rev, String reason, int principalId, Instant now) {
        List<ControlledDocumentApprovalStep> cycle =
                approvalStepRepository.findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle());
        notificationService.retireRequests(cycle.stream().map(st -> "doc-approval:" + st.getExternalId()).toList());
        for (ControlledDocumentApprovalStep st : cycle) {
            if ("PENDING".equals(st.getStatus()) || "WAITING".equals(st.getStatus())) {
                st.setStatus("REMOVED");
                st.setChangeReason(reason);
                st.setDecidedAt(now);
                st.setDecidedByUserId(principalId);
                st.setUpdatedAt(now);
                if (st.getWorkTaskId() != null) {
                    workTaskService.cancelExternally(st.getWorkTaskId(), reason, principalId);
                }
            }
        }
    }

    @Transactional
    public void approveRevision(String docExternalId, String revExternalId, String note, int principalId) {
        requirePublisher(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        requirePreviousPublication(doc);
        if (!"IN_REVIEW".equals(rev.getStatus())
                && !("DRAFT".equals(rev.getStatus()) && identityPort.isAdmin(principalId))) {
            throw new BusinessException("revision cannot be approved from status " + rev.getStatus());
        }
        List<ControlledDocumentApprovalStep> active = approvalStepRepository
                .findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle())
                .stream()
                .filter(st -> !"REPLACED".equals(st.getStatus()) && !"REMOVED".equals(st.getStatus()) && !"SKIPPED".equals(st.getStatus()))
                .toList();
        if (active.isEmpty() && !identityPort.isAdmin(principalId)) {
            throw new InvalidDataException("A reviewer is required", "docControl.error.reviewerRequired");
        }
        boolean hasUnapproved = active.stream().anyMatch(st -> !"APPROVED".equals(st.getStatus()));
        if (hasUnapproved) {
            throw new BusinessException("all assigned approvers must approve (or be removed/replaced) before finalizing approval");
        }

        String from = rev.getStatus();
        Instant now = Instant.now(clock);
        rev.setStatus("APPROVED");
        rev.setApprovedByUserId(principalId);
        rev.setApprovedAt(now);
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_DRAFT_REVISION,
                true, note, principalId);
        eventService.record(SUBJECT_TYPE, doc.getId(), "APPROVE_REVISION", from, "APPROVED",
                principalId, note, Map.of("revision", rev.getRevisionLabel()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "APPROVE REVISION", "Approve " + doc.getCode() + " " + rev.getRevisionLabel());

        enqueueFinalizationForImsManagers(doc, rev, principalId);
    }

    /**
     * Generates a final signed Word ({@code .docx}) copy of an {@code APPROVED} or {@code EFFECTIVE}
     * revision by embedding the approval table and all approvers' uploaded signature images (via Apache POI),
     * storing it into DMS while keeping the original unsigned revision completely untouched.
     */
    @Transactional
    public DocControlDocumentPort.StoredDocument generateSignedDocx(String docExternalId, String revExternalId, int principalId) {
        requirePublisher(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"APPROVED".equals(rev.getStatus()) && !"EFFECTIVE".equals(rev.getStatus())) {
            throw new BusinessException("signed Word copy can only be generated for APPROVED or EFFECTIVE revisions");
        }
        if (rev.getFileDetailsId() == null) {
            throw new InvalidDataException("no Word (.docx) file is attached to this revision",
                    "docControl.document.error.noDocxAttached");
        }
        DocControlDocumentPort.DocumentRef ref = documentPort.resolveControlledForViewer(null, rev.getFileDetailsId(), principalId);
        if (!ref.accessible() || ref.extension() == null || !"docx".equalsIgnoreCase(ref.extension())) {
            throw new InvalidDataException("attached revision must be a readable Word (.docx) file to embed signatures",
                    "docControl.document.error.notDocx");
        }

        byte[] unsignedBytes = documentPort.readControlledRevision(
                rev.getFileDetailsId(), principalId, DocxTemplateEngine.MAX_BYTES);

        List<ControlledDocumentApprovalStep> approvedSteps = approvalStepRepository
                .findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle())
                .stream()
                .filter(st -> "APPROVED".equals(st.getStatus()))
                .sorted(Comparator.comparingInt(ControlledDocumentApprovalStep::getStageNumber)
                        .thenComparingInt(ControlledDocumentApprovalStep::getStepOrder)
                        .thenComparingInt(ControlledDocumentApprovalStep::getId))
                .toList();

        Set<Integer> signerIds = new HashSet<>();
        for (ControlledDocumentApprovalStep st : approvedSteps) {
            signerIds.add(signerOf(st));
        }
        if (signerIds.isEmpty() && rev.getApprovedByUserId() != null) {
            signerIds.add(rev.getApprovedByUserId());
        }
        if (signerIds.isEmpty()) {
            signerIds.add(principalId);
        }

        Map<Integer, DocControlIdentityPort.UserSummary> users = identityPort.findUsersById(signerIds);
        Map<Integer, UserSignatureService.SignatureDTO> signatures = signatureService.mapByUserIds(signerIds);

        List<DocxTemplateEngine.SignerStamp> stamps = new ArrayList<>();
        if (!approvedSteps.isEmpty()) {
            for (ControlledDocumentApprovalStep st : approvedSteps) {
                int uid = signerOf(st);
                UserSignatureService.SignatureDTO sig = signatures.get(uid);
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
            UserSignatureService.SignatureDTO sig = signatures.get(uid);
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

        int targetFolderId = resolveUnitDmsFolderId(doc.getOwnerUnitId(), principalId);

        String signedName = doc.getCode() + "-" + rev.getRevisionLabel() + "-signed.docx";
        boolean keepHidden = !"EFFECTIVE".equals(rev.getStatus());
        DocControlDocumentPort.StoredDocument stored = documentPort.storeGeneratedFile(
                targetFolderId, signedName, DocxTemplateEngine.DOCX_CONTENT_TYPE, signedDocx,
                "نسخه امضاشده سند کنترل‌شده " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                keepHidden, principalId);

        rev.setSignedFileInfoId(stored.fileInfoId());
        rev.setSignedFileDetailsId(stored.fileDetailsId());
        revisionRepository.saveAndFlush(rev);

        eventService.record(SUBJECT_TYPE, doc.getId(), "STAMP_SIGNED_DOCX", rev.getStatus(), rev.getStatus(),
                principalId, signedName, Map.of(
                        "revision", rev.getRevisionLabel(),
                        "signedFileDetailsId", stored.fileDetailsId(),
                        "signerCount", stamps.size()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "STAMP SIGNED CONTROLLED DOCUMENT", "Generate signed docx " + signedName + " for " + doc.getCode());
        return stored;
    }

    /** Whose signature an approved step carries: who decided it - an administrator may decide in the approver's place. */
    private static int signerOf(ControlledDocumentApprovalStep step) {
        return step.getDecidedByUserId() != null ? step.getDecidedByUserId() : step.getApproverUserId();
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
        requirePublisher(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        ControlledDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"APPROVED".equals(rev.getStatus())) {
            throw new BusinessException("only APPROVED revisions can be published as EFFECTIVE");
        }
        requireNotInFuture(effectiveFrom);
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
            DocControlDocumentPort.DocumentRef ref = documentPort.resolveControlledForViewer(null, rev.getFileDetailsId(), principalId);
            if (ref.accessible() && "docx".equalsIgnoreCase(ref.extension())) {
                generateSignedDocx(docExternalId, revExternalId, principalId);
            }
        }

        // Publication must not change search visibility of another document linked by reference.
        if (rev.getFileDetailsId() != null) {
            DocControlDocumentPort.DocumentRef revRef = documentPort.resolveControlledForViewer(null, rev.getFileDetailsId(), principalId);
            if (revRef.fileInfoId() != null && revRef.fileName() != null
                    && revRef.fileName().equalsIgnoreCase(buildUploadFileName(doc.getCode(),
                            rev.getRevisionLabel(), revRef.fileName()))) {
                documentPort.setFileSearchHidden(revRef.fileInfoId(), false);
            }
        }
        if (rev.getSignedFileInfoId() != null) {
            documentPort.setFileSearchHidden(rev.getSignedFileInfoId(), false);
        }

        eventService.record(SUBJECT_TYPE, doc.getId(), "PUBLISH_REVISION", prevDocStatus, "ACTIVE",
                principalId, null, Map.of("revision", rev.getRevisionLabel(), "effectiveFrom", effDate.toString()));
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "PUBLISH CONTROLLED DOCUMENT", "Publish " + doc.getCode() + " " + rev.getRevisionLabel());

        // Close all pooled IMS manager finalization & check tasks once published EFFECTIVE.
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_FINALIZE,
                true, "سند نافذ (EFFECTIVE) شد", principalId);
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_CONTROL_CHECK,
                true, "سند نافذ (EFFECTIVE) شد", principalId);

        Set<Integer> authors = new HashSet<>(List.of(doc.getCreatedByUserId(), rev.getCreatedByUserId()));
        authors.remove(principalId);
        authors.removeIf(userId -> !isCleared(doc, userId));
        for (int uid : authors) {
            notificationService.notifyUser(uid, NotificationKind.DOCUMENT_PUBLISHED,
                    "سند نافذ شد: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                    doc.getTitle(), SUBJECT_TYPE, doc.getId(), "/document-control/documents/" + doc.getExternalId(), null);
        }
    }

    @Transactional
    public void markObsolete(String docExternalId, String reason, int principalId) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidDataException("reason is required to obsolete a document", "docControl.error.reasonRequired");
        }
        requirePublisher(principalId);
        ControlledDocument doc = lockDocument(docExternalId, principalId);
        if ("OBSOLETE".equals(doc.getStatus())) {
            throw new InvalidDataException("the document is already obsolete", "docControl.error.alreadyObsolete");
        }
        Instant now = Instant.now(clock);
        for (ControlledDocumentRevision rev : revisionRepository.findByDocumentIdOrderByRevisionNumberDesc(doc.getId())) {
            // The one in force and any still on its way: a draft left open could be published and revive the document.
            if (Set.of("EFFECTIVE", "DRAFT", "PENDING_CONTROL_CHECK", "IN_REVIEW", "APPROVED").contains(rev.getStatus())) {
                withdrawOpenSteps(rev, reason.trim(), principalId, now);
                rev.setStatus("OBSOLETE");
                rev.setSupersededAt(now);
            }
        }
        for (String kind : List.of(TASK_KIND_CONTROL_CHECK, TASK_KIND_FINALIZE, TASK_KIND_DRAFT_REVISION)) {
            workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), kind, false, reason, principalId);
        }
        String from = doc.getStatus();
        doc.setStatus("OBSOLETE");
        doc.setUpdatedAt(now);
        eventService.record(SUBJECT_TYPE, doc.getId(), "OBSOLETE", from, "OBSOLETE", principalId, reason, null);
        auditPort.record(EntityEnum.ControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "OBSOLETE CONTROLLED DOCUMENT", "Mark obsolete " + doc.getCode() + ": " + reason.trim());
    }

    /** Internal helper used when a Word form submission attaches a generated file to a controlled document. */
    @Transactional
    public void attachGeneratedRevision(int documentId, int fileInfoId, int fileDetailsId,
                                        String summary, int principalId) {
        ControlledDocument doc = documentRepository.findForUpdateById(documentId)
                .orElseThrow(() -> new ResourceNotFoundException("controlled document not found, id=" + documentId));
        requireRevisionAuthor(doc, principalId);
        scopeService.requireWrite(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(),
                doc.getCreatedByUserId().equals(principalId), "controlled document");
        if ("OBSOLETE".equals(doc.getStatus())) {
            throw new InvalidDataException("cannot add a revision to an obsolete document", "docControl.error.alreadyObsolete");
        }
        if (doc.getFileInfoId() == null) {
            doc.setFileInfoId(fileInfoId);
        }
        Instant now = Instant.now(clock);
        ControlledDocumentRevision rev = createRevisionInternal(doc, fileDetailsId, summary, principalId, now);
        eventService.record(SUBJECT_TYPE, doc.getId(), "ATTACH_FORM_REVISION", doc.getStatus(), doc.getStatus(),
                principalId, summary, Map.of("revision", rev.getRevisionLabel(), "fileDetailsId", fileDetailsId));
    }

    // ------------------------------------------------------------------ internals

    private int resolveUnitDmsFolderId(Integer ownerUnitId, int principalId) {
        documentPort.requireDocControlRootFolderId();
        List<String> segments = ownerUnitId != null
                ? orgUnitService.hierarchyNamesOf(ownerUnitId)
                : List.of("General");
        return documentPort.ensureDocControlHierarchy(segments, principalId)
                .orElseGet(documentPort::requireDocControlRootFolderId);
    }

    private boolean isOwnUnitDraftSubmitter(int principalId, Integer ownerUnitId) {
        if (!identityPort.hasAuthority(principalId, "DOC_CONTROL_SUBMIT_DRAFT")
                && !identityPort.hasAuthority(principalId, "DOC_CONTROL_DOCUMENT_MANAGE")) {
            return false;
        }
        if (ownerUnitId == null) {
            return false;
        }
        return identityPort.findUser(principalId)
                .map(u -> Objects.equals(u.orgUnitId(), ownerUnitId))
                .orElse(false);
    }

    private static String buildUploadFileName(String code, String revLabel, String originalName) {
        String ext = "docx";
        if (originalName != null && !originalName.isBlank()) {
            int dot = originalName.lastIndexOf('.');
            if (dot > 0 && dot < originalName.length() - 1) {
                String candidate = originalName.substring(dot + 1).trim().replaceAll("[^A-Za-z0-9]", "");
                if (!candidate.isEmpty()) {
                    ext = candidate.toLowerCase();
                }
            }
        }
        return code + "-" + revLabel + "." + ext;
    }

    private static String safeContentType(String contentType) {
        return (contentType == null || contentType.isBlank()) ? "application/octet-stream" : contentType;
    }

    private ControlledDocumentApprovalStep createApprovalStepInternal(ControlledDocument doc, ControlledDocumentRevision rev,
                                                               int stepOrder, int stageNumber, String stageRule,
                                                               int approverUserId, String roleLabel,
                                                               boolean activateNow, int principalId, Instant now) {
        if (!identityPort.requireUser(approverUserId).enabled()) {
            throw new InvalidDataException("Inactive approver", "docControl.error.inactiveApprover");
        }
        if (!isCleared(doc, approverUserId)) {
            throw new InvalidDataException("approver not cleared for the document's level, userId=" + approverUserId,
                    "docControl.error.approverNotCleared");
        }
        String cleanRole = (roleLabel == null || roleLabel.isBlank()) ? "تأییدکننده" : roleLabel.trim();
        ControlledDocumentApprovalStep step = new ControlledDocumentApprovalStep();
        step.setExternalId(UUID.randomUUID().toString());
        step.setRevisionId(rev.getId());
        step.setReviewCycle(rev.getReviewCycle());
        step.setStepOrder(stepOrder);
        step.setStageNumber(Math.max(1, stageNumber));
        step.setStageRule("ANY".equalsIgnoreCase(stageRule) ? "ANY" : "ALL");
        step.setRoleLabel(cleanRole);
        step.setApproverUserId(approverUserId);
        step.setStatus(activateNow ? "PENDING" : "WAITING");
        step.setCreatedByUserId(principalId);
        step.setCreatedAt(now);
        step.setUpdatedAt(now);
        approvalStepRepository.save(step);

        if (activateNow) {
            activateStepTaskAndNotify(doc, rev, step, principalId);
        }
        return step;
    }

    private void activateStepTaskAndNotify(ControlledDocument doc, ControlledDocumentRevision rev,
                                           ControlledDocumentApprovalStep step, int principalId) {
        String linkUrl = "/document-control/documents/" + doc.getExternalId();
        if (!isCleared(doc, step.getApproverUserId())) {
            // Assigned while cleared, and not any more: the step waits for them, and the managers - not they - are told.
            step.setStatus("PENDING");
            step.setUpdatedAt(Instant.now(clock));
            warnApprover(doc, rev, step, principalId, "docControl.notify.notClearedApprover", "doc-approver-not-cleared:");
            return;
        }
        // notifyAssignee = false so the approver receives ONE single domain notification (fixes duplicate inbox alerts).
        WorkTaskDTO task = workTaskService.createTask(
                SUBJECT_TYPE, doc.getId(), doc.getOwnerUnitId(), "DOCUMENT_APPROVAL",
                "بررسی و تأیید سند " + doc.getCode() + " (" + rev.getRevisionLabel() + ") — " + step.getRoleLabel(),
                doc.getTitle(), step.getApproverUserId(), principalId, WorkTaskPriority.HIGH, null, linkUrl,
                false, principalId);
        step.setWorkTaskId(task.id());
        step.setStatus("PENDING");
        step.setUpdatedAt(Instant.now(clock));

        notificationService.notifyUser(step.getApproverUserId(), NotificationKind.DOCUMENT_REVIEW_REQUESTED,
                "درخواست تأیید سند: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                "مرحله " + step.getStageNumber() + " — " + step.getRoleLabel() + " — " + doc.getTitle(),
                SUBJECT_TYPE, doc.getId(), linkUrl,
                "doc-approval:" + step.getExternalId());
        if (!identityPort.requireUser(step.getApproverUserId()).enabled()) {
            warnInactiveApprover(doc, rev, step, principalId);
        }
    }

    /** The account of somebody whose decision is awaited was disabled: the managers replace them, or the review stands still. */
    @Transactional
    public void approverDisabled(int userId, int actorId) {
        for (ControlledDocumentApprovalStep step :
                approvalStepRepository.findByApproverUserIdAndStatusOrderByCreatedAtDesc(userId, "PENDING")) {
            revisionRepository.findById(step.getRevisionId())
                    .filter(rev -> "IN_REVIEW".equals(rev.getStatus()) && rev.getReviewCycle() == step.getReviewCycle())
                    .ifPresent(rev -> documentRepository.findById(rev.getDocumentId())
                            .ifPresent(doc -> warnInactiveApprover(doc, rev, step, actorId)));
        }
    }

    /** The account of a draft's author was disabled: only its author corrects a draft, so the managers hand it over. */
    @Transactional
    public void authorDisabled(int userId) {
        for (ControlledDocumentRevision rev : revisionRepository.findByCreatedByUserIdAndStatus(userId, "DRAFT")) {
            documentRepository.findById(rev.getDocumentId()).filter(doc -> !"OBSOLETE".equals(doc.getStatus()))
                    .ifPresent(doc -> warnInactiveAuthor(doc, rev));
        }
    }

    private void warnInactiveAuthor(ControlledDocument doc, ControlledDocumentRevision rev) {
        for (int uid : managersOrAdministrators(doc, rev.getCreatedByUserId())) {
            notificationService.notifyUser(uid, NotificationKind.SYSTEM,
                    messages.get("docControl.notify.inactiveAuthor.title", doc.getCode(), rev.getRevisionLabel()),
                    messages.get("docControl.notify.inactiveAuthor.body"),
                    SUBJECT_TYPE, doc.getId(), "/document-control/documents/" + doc.getExternalId(),
                    inactiveAuthorKey(rev) + rev.getCreatedByUserId() + ":" + uid);
        }
    }

    private void warnNotClearedAuthor(ControlledDocument doc, ControlledDocumentRevision rev) {
        for (int uid : managersOrAdministrators(doc, rev.getCreatedByUserId())) {
            notificationService.notifyUser(uid, NotificationKind.SYSTEM,
                    messages.get("docControl.notify.notClearedAuthor.title", doc.getCode(), rev.getRevisionLabel()),
                    messages.get("docControl.notify.notClearedAuthor.body"),
                    SUBJECT_TYPE, doc.getId(), "/document-control/documents/" + doc.getExternalId(),
                    "doc-author-not-cleared:" + rev.getExternalId() + ":" + uid);
        }
    }

    /** A role taken from a person may have been their clearance: the pooled work on what they may not read goes (issue 153). */
    @org.springframework.context.event.EventListener
    @Transactional
    public void withdrawFromUncleared(com.hnp.filemanagement.identity.domain.UserService.RolesChanged event) {
        withdrawFromUncleared(event.userId(), event.actorId());
    }

    @org.springframework.context.event.EventListener
    @Transactional
    public void withdrawFromUncleared(com.hnp.filemanagement.identity.domain.RoleService.RolePermissionsRemoved event) {
        if (event.removed().contains(com.hnp.filemanagement.identity.domain.PermissionEnum.DOC_CONTROL_READ_CONFIDENTIAL)
                || event.removed().contains(com.hnp.filemanagement.identity.domain.PermissionEnum.DOC_CONTROL_READ_HIGHLY_CONFIDENTIAL)) {
            event.userIds().forEach(userId -> withdrawFromUncleared(userId, event.actorId()));
        }
    }

    private void withdrawFromUncleared(int userId, int actorId) {
        Set<Integer> uncleared = documentRepository.findAllById(workTaskService.subjectsOfOpenDocumentPools(userId)).stream()
                .filter(doc -> !isCleared(doc, userId)).map(ControlledDocument::getId).collect(Collectors.toSet());
        if (!uncleared.isEmpty()) {
            workTaskService.retireDocumentPools(userId, uncleared, actorId);
        }
    }

    private static String inactiveAuthorKey(ControlledDocumentRevision rev) {
        return "doc-author-inactive:" + rev.getExternalId() + ":";
    }

    /** Whoever puts right what somebody who has left leaves standing, themself excepted. */
    private Set<Integer> managersOrAdministrators(ControlledDocument doc, int exceptUserId) {
        Set<Integer> recipients = new HashSet<>(findAllImsDocumentManagers(doc));
        if (recipients.isEmpty()) {
            recipients.addAll(identityPort.findActiveAdministratorIds());
        }
        recipients.remove(exceptUserId);
        return recipients;
    }

    private void warnInactiveApprover(ControlledDocument doc, ControlledDocumentRevision rev,
                                      ControlledDocumentApprovalStep step, int actorId) {
        warnApprover(doc, rev, step, actorId, "docControl.notify.inactiveApprover", "doc-approver-inactive:");
    }

    /** Tells whoever may replace an approver that this one cannot decide, and why ({@code messageCode}). */
    private void warnApprover(ControlledDocument doc, ControlledDocumentRevision rev, ControlledDocumentApprovalStep step, int actorId,
                              String messageCode, String key) {
        for (int uid : managersOrAdministrators(doc, step.getApproverUserId())) {
            notificationService.notifyUser(uid, NotificationKind.SYSTEM,
                    messages.get(messageCode + ".title", doc.getCode(), rev.getRevisionLabel()),
                    messages.get(messageCode + ".body", step.getRoleLabel()),
                    SUBJECT_TYPE, doc.getId(), "/document-control/documents/" + doc.getExternalId(),
                    key + step.getExternalId() + ":" + uid);
        }
    }

    /**
     * Evaluates the stage that just progressed:
     * <ol>
     *   <li>If the stage uses {@code ANY} and one member approved or returned, all remaining {@code PENDING}
     *       peers in the same stage are marked {@code SKIPPED} and their work tasks are cancelled.</li>
     *   <li>In {@code SEQUENTIAL} mode, if no {@code PENDING}/{@code RETURNED} steps remain active and
     *       {@code WAITING} steps exist in a later stage, the lowest waiting stage activates immediately.</li>
     *   <li>If no {@code PENDING}, {@code WAITING}, or {@code RETURNED} steps remain (and at least one
     *       step was {@code APPROVED}), the revision auto-transitions to {@code APPROVED}.</li>
     * </ol>
     */
    private void advanceStagesOrApprove(ControlledDocument doc, ControlledDocumentRevision rev,
                                        int affectedStageNumber, int principalId, Instant now) {
        List<ControlledDocumentApprovalStep> cycleSteps = approvalStepRepository
                .findByRevisionIdAndReviewCycleOrderByStepOrderAscIdAsc(rev.getId(), rev.getReviewCycle());

        List<ControlledDocumentApprovalStep> stageSteps = cycleSteps.stream()
                .filter(st -> st.getStageNumber() == affectedStageNumber)
                .filter(st -> !"REPLACED".equals(st.getStatus()) && !"REMOVED".equals(st.getStatus()))
                .toList();

        boolean stageIsAny = stageSteps.stream().anyMatch(st -> "ANY".equalsIgnoreCase(st.getStageRule()));
        boolean stageDecided = stageSteps.stream().anyMatch(st ->
                "APPROVED".equals(st.getStatus()) || "RETURNED".equals(st.getStatus()));
        if (stageIsAny && stageDecided) {
            notificationService.retireRequests(stageSteps.stream()
                    .filter(peer -> "PENDING".equals(peer.getStatus()) || "WAITING".equals(peer.getStatus()))
                    .map(peer -> "doc-approval:" + peer.getExternalId()).toList());
            for (ControlledDocumentApprovalStep peer : stageSteps) {
                if ("PENDING".equals(peer.getStatus()) || "WAITING".equals(peer.getStatus())) {
                    peer.setStatus("SKIPPED");
                    peer.setChangeReason("تصمیم یکی از اعضای مرحله کافی بود");
                    peer.setDecidedAt(now);
                    peer.setDecidedByUserId(principalId);
                    peer.setUpdatedAt(now);
                    if (peer.getWorkTaskId() != null) {
                        workTaskService.cancelExternally(peer.getWorkTaskId(), "تصمیم یکی از اعضای مرحله کافی بود", principalId);
                    }
                }
            }
        }

        List<ControlledDocumentApprovalStep> nonTerminal = cycleSteps.stream()
                .filter(st -> !"REPLACED".equals(st.getStatus())
                        && !"REMOVED".equals(st.getStatus())
                        && !"SKIPPED".equals(st.getStatus()))
                .toList();

        boolean anyPendingOrReturned = nonTerminal.stream()
                .anyMatch(st -> "PENDING".equals(st.getStatus()) || "RETURNED".equals(st.getStatus()));
        List<ControlledDocumentApprovalStep> waiting = nonTerminal.stream()
                .filter(st -> "WAITING".equals(st.getStatus()))
                .toList();

        if (!anyPendingOrReturned && !waiting.isEmpty()) {
            int nextStage = waiting.stream().mapToInt(ControlledDocumentApprovalStep::getStageNumber).min().orElseThrow();
            for (ControlledDocumentApprovalStep next : waiting) {
                if (next.getStageNumber() == nextStage) {
                    activateStepTaskAndNotify(doc, rev, next, principalId);
                }
            }
            eventService.record(SUBJECT_TYPE, doc.getId(), "ADVANCE_APPROVAL_STAGE", "IN_REVIEW", "IN_REVIEW",
                    principalId, "فعال‌سازی مرحله " + nextStage,
                    Map.of("revision", rev.getRevisionLabel(), "nextStage", nextStage));
            return;
        }

        boolean anyApproved = nonTerminal.stream().anyMatch(st -> "APPROVED".equals(st.getStatus()));
        if (!anyPendingOrReturned && waiting.isEmpty() && anyApproved) {
            rev.setStatus("APPROVED");
            rev.setApprovedByUserId(principalId);
            rev.setApprovedAt(now);
            rev.setReturnedReason(null);
            eventService.record(SUBJECT_TYPE, doc.getId(), "APPROVE_REVISION", "IN_REVIEW", "APPROVED",
                    principalId, "تمامی مراحل تأیید سند تکمیل شد", Map.of("revision", rev.getRevisionLabel()));
            enqueueFinalizationForImsManagers(doc, rev, principalId);
        }
    }

    private void enqueueFinalizationForImsManagers(ControlledDocument doc, ControlledDocumentRevision rev, int actorId) {
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_CONTROL_CHECK,
                true, "تأیید سند تکمیل شد", actorId);
        workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_FINALIZE,
                false, "بروزرسانی کارتابل نهایی‌سازی", actorId);

        String link = "/document-control/documents/" + doc.getExternalId();
        String taskTitle = "نهایی‌سازی و انتشار سند " + doc.getCode() + " (" + rev.getRevisionLabel() + ")";
        String taskDesc = "تمامی مراحل تأیید سند «" + doc.getTitle() + "» تکمیل شد؛ آماده نهایی‌سازی (EFFECTIVE) و درج امضا است.";

        Set<Integer> publishers = findAllImsPublishers(doc);
        for (int uid : publishers) {
            workTaskService.createTask(SUBJECT_TYPE, doc.getId(), doc.getOwnerUnitId(), TASK_KIND_FINALIZE,
                    taskTitle, taskDesc, uid, null, WorkTaskPriority.HIGH, null, link, false, actorId);
        }
        notifyManagersAndAuthor(doc, rev, NotificationKind.DOCUMENT_APPROVED,
                "آماده نهایی‌سازی و انتشار سند: " + doc.getCode() + " (" + rev.getRevisionLabel() + ")",
                taskDesc, actorId);
        if (publishers.isEmpty()) {
            notifyAdministrators(doc, NotificationKind.DOCUMENT_APPROVED,
                    "docControl.notify.noPublisher.title", "docControl.notify.noPublisher.body", rev, actorId);
        }
    }

    private void notifyManagersAndAuthor(ControlledDocument doc, ControlledDocumentRevision rev,
                                         NotificationKind kind, String title, String body, int actorId) {
        Set<Integer> recipients = new HashSet<>(findAllImsDocumentManagers(doc));
        recipients.add(doc.getCreatedByUserId());
        recipients.add(rev.getCreatedByUserId());
        recipients.remove(actorId);
        recipients.removeIf(userId -> !isCleared(doc, userId));
        String link = "/document-control/documents/" + doc.getExternalId();
        for (int uid : recipients) {
            notificationService.notifyUser(uid, kind, title, body, SUBJECT_TYPE, doc.getId(), link, null);
        }
    }

    private boolean isParticipant(ControlledDocument doc, int userId) {
        return Objects.equals(doc.getCreatedByUserId(), userId) || isImsDocumentCoordinator(userId);
    }

    private ControlledDocumentRevision createRevisionInternal(ControlledDocument doc, Integer fileDetailsId,
                                                       String changeSummary, int principalId, Instant now) {
        List<ControlledDocumentRevision> existing = revisionRepository.findByDocumentIdOrderByRevisionNumberDesc(doc.getId());
        requireFinalRevision(existing);
        int nextNum = existing.isEmpty() ? 1 : existing.get(0).getRevisionNumber() + 1;
        ControlledDocumentRevision rev = new ControlledDocumentRevision();
        rev.setExternalId(UUID.randomUUID().toString());
        rev.setDocumentId(doc.getId());
        rev.setRevisionNumber(nextNum);
        rev.setRevisionLabel(String.format("Rev-%02d", nextNum));
        rev.setFileDetailsId(fileDetailsId);
        rev.setReviewCycle(1);
        rev.setApprovalMode("SEQUENTIAL");
        rev.setChangeSummary(changeSummary != null && !changeSummary.isBlank() ? changeSummary.trim() : null);
        rev.setStatus("DRAFT");
        rev.setCreatedByUserId(principalId);
        rev.setCreatedAt(now);
        revisionRepository.save(rev);
        return rev;
    }

    /** The document, held for a change to it by somebody cleared for its level - every change begins here (issue 153). */
    private ControlledDocument lockDocument(String externalId, int principalId) {
        ControlledDocument doc = documentRepository.findForUpdateByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("controlled document not found"));
        requireCleared(doc, principalId);
        return doc;
    }

    // Finalization tasks are keyed by document. A successor can be drafted while the approved
    // revision awaits publication, but cannot take over that document's queue yet.
    private void requirePreviousPublication(ControlledDocument doc) {
        if (revisionRepository.findByDocumentIdAndStatus(doc.getId(), "APPROVED").isPresent()) {
            throw new InvalidDataException("Pending publication", "docControl.error.publishFirst");
        }
    }

    private static void requireFinalRevision(List<ControlledDocumentRevision> existing) {
        if (!existing.isEmpty() && !Set.of("APPROVED", "EFFECTIVE").contains(existing.getFirst().getStatus())) {
            throw new InvalidDataException("Approve the current revision first", "docControl.error.approveFirst");
        }
    }

    private ControlledDocument requireByExternalId(String externalId) {
        return documentRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("controlled document not found, id=" + externalId));
    }

    private ControlledDocumentRevision requireRevision(ControlledDocument doc, String revExternalId) {
        ControlledDocumentRevision rev = revisionRepository.findByExternalId(revExternalId)
                .orElseThrow(() -> new ResourceNotFoundException("document revision not found"));
        if (!rev.getDocumentId().equals(doc.getId())) {
            throw new InvalidDataException("revision does not belong to document");
        }
        return rev;
    }

    private static void requireConsistentMember(List<ControlledDocumentApprovalStep> steps, int stage,
                                                String rule, int userId) {
        for (var member : steps) {
            if (member.getStageNumber() != stage || "REPLACED".equals(member.getStatus())
                    || "REMOVED".equals(member.getStatus())) continue;
            if (!rule.equals(member.getStageRule()) || member.getApproverUserId().equals(userId)) {
                throw new InvalidDataException("Inconsistent approval stage", "docControl.error.invalidStage");
            }
        }
    }

    private void closeResolvedReturn(ControlledDocument doc, ControlledDocumentRevision rev,
                                     List<ControlledDocumentApprovalStep> steps, int principalId) {
        if (steps.stream().noneMatch(step -> "RETURNED".equals(step.getStatus()))) {
            rev.setReturnedReason(null);
            workTaskService.closeOpenTasksBySubjectAndKind(SUBJECT_TYPE, doc.getId(), TASK_KIND_CONTROL_CHECK,
                    true, "رفع برگشت با تغییر تأییدکننده", principalId);
        }
    }

    private static void requireCurrentCycle(ControlledDocumentRevision revision, ControlledDocumentApprovalStep step) {
        if (step.getReviewCycle() != revision.getReviewCycle()) {
            throw new InvalidDataException("Outdated review cycle", "docControl.error.staleReview");
        }
    }

    private ControlledDocumentApprovalStep requireApprovalStep(ControlledDocumentRevision rev, String stepExternalId) {
        ControlledDocumentApprovalStep step = approvalStepRepository.findByExternalId(stepExternalId)
                .orElseThrow(() -> new ResourceNotFoundException("approval step not found"));
        if (!step.getRevisionId().equals(rev.getId())) {
            throw new InvalidDataException("approval step does not belong to revision");
        }
        return step;
    }

    private ControlledDocumentDTO toDto(ControlledDocument d, Map<Integer, OrgUnitService.OrgUnitDTO> units, int principalId) {
        String folderLabel = d.getFolderId() == null ? null
                : documentPort.folderLabelIfReadable(d.getFolderId(), principalId).orElse(null);
        return ControlledDocumentDTO.of(d, units, folderLabel,
                revisionRepository.findByDocumentIdAndStatus(d.getId(), "EFFECTIVE").orElse(null));
    }

    private static boolean isActive(DocControlIdentityPort.UserSummary user) {
        return user != null && user.enabled();
    }

    private static String nameOf(Map<Integer, DocControlIdentityPort.UserSummary> users, Integer id) {
        if (id == null) return null;
        DocControlIdentityPort.UserSummary u = users.get(id);
        return u != null ? u.displayLabel() : "#" + id;
    }
}

package com.hnp.filemanagement.ims.document.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsNumberingService;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.ImsScopeService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.persistence.ImsControlledDocumentRepository;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * ISO 9001 §7.5 Controlled Document & Revision Lifecycle service (roadmap 8.19).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>System-wide unique document code (issued centrally via {@link ImsNumberingService} or verified unique).</li>
 *   <li>At most one {@code EFFECTIVE} revision per document: publishing a new revision atomically
 *       supersedes the prior effective revision in the same transaction, backed by DB partial unique index.</li>
 *   <li>Every linked DMS file/revision is resolved through {@link ImsDocumentPort} with full folder access checks.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class ImsControlledDocumentService {

    public static final String SUBJECT_TYPE = "CONTROLLED_DOCUMENT";
    private static final Set<String> VALID_TYPES = Set.of("PR", "WI", "BL", "FR", "PL", "ST");

    public record ControlledDocumentDTO(
            int id, String externalId, String code, String documentType, String title,
            Integer ownerUnitId, String ownerUnitName, Integer folderId, String folderLabel,
            Integer fileInfoId, int reviewCycleMonths, LocalDate nextReviewDate,
            String status, ImsConfidentiality confidentiality,
            String effectiveRevisionLabel, Instant createdAt
    ) {}

    public record RevisionDTO(
            int id, String externalId, int revisionNumber, String revisionLabel,
            String changeSummary, String status, LocalDate effectiveFrom, Instant supersededAt,
            String approvedByName, Instant approvedAt, String publishedByName, Instant publishedAt,
            ImsDocumentPort.DocumentRef fileRef, Instant createdAt
    ) {}

    private final ImsControlledDocumentRepository documentRepository;
    private final ImsDocumentRevisionRepository revisionRepository;
    private final ImsNumberingService numberingService;
    private final OrgUnitService orgUnitService;
    private final ImsScopeService scopeService;
    private final ImsRecordEventService eventService;
    private final ImsDocumentPort documentPort;
    private final ImsIdentityPort identityPort;
    private final ImsAuditPort auditPort;
    private final NotificationService notificationService;
    private final Clock clock;

    public ImsControlledDocumentService(ImsControlledDocumentRepository documentRepository,
                                        ImsDocumentRevisionRepository revisionRepository,
                                        ImsNumberingService numberingService,
                                        OrgUnitService orgUnitService,
                                        ImsScopeService scopeService,
                                        ImsRecordEventService eventService,
                                        ImsDocumentPort documentPort,
                                        ImsIdentityPort identityPort,
                                        ImsAuditPort auditPort,
                                        NotificationService notificationService,
                                        Clock clock) {
        this.documentRepository = documentRepository;
        this.revisionRepository = revisionRepository;
        this.numberingService = numberingService;
        this.orgUnitService = orgUnitService;
        this.scopeService = scopeService;
        this.eventService = eventService;
        this.documentPort = documentPort;
        this.identityPort = identityPort;
        this.auditPort = auditPort;
        this.notificationService = notificationService;
        this.clock = clock;
    }

    public List<ControlledDocumentDTO> listVisible(int principalId) {
        Map<Integer, OrgUnitService.OrgUnitDTO> units = orgUnitService.mapAll();
        return documentRepository.findAllByOrderByCodeAsc().stream()
                .filter(d -> scopeService.canRead(principalId, d.getOwnerUnitId(), d.getConfidentiality(),
                        d.getCreatedByUserId().equals(principalId)))
                .map(d -> toDto(d, units, principalId))
                .toList();
    }

    public ControlledDocumentDTO getByExternalId(String externalId, int principalId) {
        ImsControlledDocument doc = requireByExternalId(externalId);
        scopeService.requireRead(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(),
                doc.getCreatedByUserId().equals(principalId), "controlled document " + doc.getCode());
        return toDto(doc, orgUnitService.mapAll(), principalId);
    }

    public List<RevisionDTO> listRevisions(String docExternalId, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        scopeService.requireRead(principalId, doc.getOwnerUnitId(), doc.getConfidentiality(),
                doc.getCreatedByUserId().equals(principalId), "controlled document " + doc.getCode());
        List<ImsDocumentRevision> revs = revisionRepository.findByDocumentIdOrderByRevisionNumberDesc(doc.getId());
        Set<Integer> userIds = revs.stream()
                .flatMap(r -> java.util.stream.Stream.of(r.getApprovedByUserId(), r.getPublishedByUserId()))
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        Map<Integer, ImsIdentityPort.UserSummary> users = identityPort.findUsersById(userIds);
        return revs.stream().map(r -> new RevisionDTO(
                r.getId(), r.getExternalId(), r.getRevisionNumber(), r.getRevisionLabel(),
                r.getChangeSummary(), r.getStatus(), r.getEffectiveFrom(), r.getSupersededAt(),
                nameOf(users, r.getApprovedByUserId()), r.getApprovedAt(),
                nameOf(users, r.getPublishedByUserId()), r.getPublishedAt(),
                documentPort.resolveForViewer(doc.getFileInfoId(), r.getFileDetailsId(), principalId),
                r.getCreatedAt()
        )).toList();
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

        if (folderId != null) {
            documentPort.requireWritableFolder(folderId, principalId);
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
        doc.setFolderId(folderId);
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
        if (fileDetailsId != null && doc.getFileInfoId() != null) {
            documentPort.requireReadable(doc.getFileInfoId(), fileDetailsId, principalId);
        }
        Instant now = Instant.now(clock);
        ImsDocumentRevision rev = createRevisionInternal(doc, fileDetailsId, changeSummary, principalId, now);
        eventService.record(SUBJECT_TYPE, doc.getId(), "ADD_REVISION", doc.getStatus(), doc.getStatus(),
                principalId, changeSummary, Map.of("revision", rev.getRevisionLabel()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "ADD CONTROLLED DOCUMENT REVISION", "Add " + rev.getRevisionLabel() + " to " + doc.getCode());
        return new RevisionDTO(rev.getId(), rev.getExternalId(), rev.getRevisionNumber(), rev.getRevisionLabel(),
                rev.getChangeSummary(), rev.getStatus(), rev.getEffectiveFrom(), rev.getSupersededAt(),
                null, null, null, null,
                documentPort.resolveForViewer(doc.getFileInfoId(), rev.getFileDetailsId(), principalId),
                rev.getCreatedAt());
    }

    @Transactional
    public void submitRevisionForReview(String docExternalId, String revExternalId, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"DRAFT".equals(rev.getStatus())) {
            throw new BusinessException("only DRAFT revisions can be submitted for review");
        }
        rev.setStatus("IN_REVIEW");
        eventService.record(SUBJECT_TYPE, doc.getId(), "SUBMIT_REVISION", "DRAFT", "IN_REVIEW",
                principalId, null, Map.of("revision", rev.getRevisionLabel()));
        auditPort.record(EntityEnum.ImsControlledDocument, doc.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "SUBMIT REVISION FOR REVIEW", "Submit " + doc.getCode() + " " + rev.getRevisionLabel());
    }

    @Transactional
    public void approveRevision(String docExternalId, String revExternalId, String note, int principalId) {
        ImsControlledDocument doc = requireByExternalId(docExternalId);
        ImsDocumentRevision rev = requireRevision(doc, revExternalId);
        if (!"IN_REVIEW".equals(rev.getStatus()) && !"DRAFT".equals(rev.getStatus())) {
            throw new BusinessException("revision cannot be approved from status " + rev.getStatus());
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
     * Publishes an {@code APPROVED} revision as {@code EFFECTIVE}, atomically superseding any
     * previously {@code EFFECTIVE} revision inside the same transaction (DOC-AC-02, DOC-AC-03).
     */
    @Transactional
    public void publishRevision(String docExternalId, String revExternalId, LocalDate effectiveFrom, int principalId) {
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

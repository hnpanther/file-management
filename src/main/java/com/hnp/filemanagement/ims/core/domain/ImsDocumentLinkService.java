package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.ims.core.persistence.ImsDocumentLinkRepository;
import com.hnp.filemanagement.ims.port.ImsAuditPort;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Set;
import java.util.UUID;

/**
 * Links IMS records to DMS documents/revisions while enforcing DOC-LINK access rules:
 * <ul>
 *   <li>Linking requires read access to the DMS file/revision.</li>
 *   <li>Evidence links pin a specific {@code fileDetailsId} revision.</li>
 *   <li>Viewing resolves each link through {@link ImsDocumentPort#resolveForViewer} so viewers
 *       without folder read access see only a redacted marker («سند محدود») — never a filename or path.</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class ImsDocumentLinkService {

    private static final Set<String> VALID_PURPOSES = Set.of(
            "EVIDENCE", "REQUIREMENT", "RELATED", "REMEDIATION_OUTPUT");

    public record DocumentLinkDTO(
            int id,
            String externalId,
            String subjectType,
            int subjectId,
            String purpose,
            String rawReference,
            String note,
            ImsDocumentPort.DocumentRef document,
            Instant createdAt
    ) {}

    private final ImsDocumentLinkRepository linkRepository;
    private final ImsDocumentPort documentPort;
    private final ImsAuditPort auditPort;
    private final Clock clock;

    public ImsDocumentLinkService(ImsDocumentLinkRepository linkRepository,
                                  ImsDocumentPort documentPort,
                                  ImsAuditPort auditPort,
                                  Clock clock) {
        this.linkRepository = linkRepository;
        this.documentPort = documentPort;
        this.auditPort = auditPort;
        this.clock = clock;
    }

    @Transactional
    public DocumentLinkDTO linkDocument(String subjectType, int subjectId, Integer fileInfoId,
                                        Integer fileDetailsId, String purpose, String rawReference,
                                        String note, int principalId) {
        String cleanPurpose = purpose == null ? "EVIDENCE" : purpose.trim().toUpperCase();
        if (!VALID_PURPOSES.contains(cleanPurpose)) {
            throw new InvalidDataException("invalid link purpose: " + purpose);
        }
        ImsDocumentPort.DocumentRef ref = null;
        if (fileInfoId != null) {
            if ("EVIDENCE".equals(cleanPurpose) && fileDetailsId == null) {
                throw new InvalidDataException("evidence link must pin a specific file revision",
                        "ims.link.error.evidenceRequiresRevision");
            }
            ref = documentPort.requireReadable(fileInfoId, fileDetailsId, principalId);
        } else if (rawReference == null || rawReference.isBlank()) {
            throw new InvalidDataException("either a DMS document or a raw reference is required",
                    "ims.error.requiredField");
        }

        ImsDocumentLink link = new ImsDocumentLink();
        link.setExternalId(UUID.randomUUID().toString());
        link.setSubjectType(subjectType);
        link.setSubjectId(subjectId);
        link.setFileInfoId(fileInfoId);
        link.setFileDetailsId(fileDetailsId);
        link.setPurpose(cleanPurpose);
        link.setRawReference(rawReference != null && !rawReference.isBlank() ? rawReference.trim() : null);
        link.setNote(note != null && !note.isBlank() ? note.trim() : null);
        link.setCreatedByUserId(principalId);
        link.setCreatedAt(Instant.now(clock));
        linkRepository.save(link);

        auditPort.record(EntityEnum.FileInfo, fileInfoId != null ? fileInfoId : subjectId, ActionEnum.UPDATE_VALUES,
                principalId, "LINK IMS DOCUMENT",
                "Link " + cleanPurpose + " on " + subjectType + "#" + subjectId
                        + " fileInfoId=" + fileInfoId + " fileDetailsId=" + fileDetailsId);

        ImsDocumentPort.DocumentRef resolved = ref != null ? ref
                : documentPort.resolveForViewer(fileInfoId, fileDetailsId, principalId);
        return new DocumentLinkDTO(link.getId(), link.getExternalId(), link.getSubjectType(), link.getSubjectId(),
                link.getPurpose(), link.getRawReference(), link.getNote(), resolved, link.getCreatedAt());
    }

    public List<DocumentLinkDTO> listForSubject(String subjectType, int subjectId, int viewerUserId) {
        var links = linkRepository.findBySubjectTypeAndSubjectIdOrderByCreatedAtDesc(subjectType, subjectId);
        var files = documentPort.resolveForViewer(links.stream().map(ImsDocumentLinkService::fileOf)
                .collect(Collectors.toSet()), viewerUserId);
        return links.stream()
                .map(link -> new DocumentLinkDTO(
                        link.getId(), link.getExternalId(), link.getSubjectType(), link.getSubjectId(),
                        link.getPurpose(), link.getRawReference(), link.getNote(), files.get(fileOf(link)),
                        link.getCreatedAt()))
                .toList();
    }

    private static ImsDocumentPort.FileKey fileOf(ImsDocumentLink link) {
        return new ImsDocumentPort.FileKey(link.getFileInfoId(), link.getFileDetailsId());
    }

    @Transactional
    public void unlink(String externalId, int principalId) {
        ImsDocumentLink link = linkRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("document link not found"));
        linkRepository.delete(link);
        auditPort.record(EntityEnum.FileInfo, link.getFileInfoId() != null ? link.getFileInfoId() : link.getSubjectId(),
                ActionEnum.DELETE, principalId, "UNLINK IMS DOCUMENT",
                "Remove document link externalId=" + externalId);
    }
}

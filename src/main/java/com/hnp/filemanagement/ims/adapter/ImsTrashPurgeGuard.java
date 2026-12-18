package com.hnp.filemanagement.ims.adapter;

import com.hnp.filemanagement.ims.core.persistence.ImsDocumentLinkRepository;
import com.hnp.filemanagement.ims.document.persistence.ImsControlledDocumentRepository;
import com.hnp.filemanagement.ims.document.persistence.ImsDocumentRevisionRepository;
import com.hnp.filemanagement.ims.document.persistence.ImsFormSubmissionRepository;
import com.hnp.filemanagement.ims.document.persistence.ImsFormTemplateVersionRepository;
import com.hnp.filemanagement.trash.TrashPurgeGuard;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Prevents permanent purge from the recycle bin whenever a DMS file or revision is referenced by
 * IMS evidence links, controlled documents, Word templates, or form submissions (roadmap 8.15 DMS-INT-07).
 *
 * <p>Stays active even when {@code filemanagement.ims.enabled=false} so historical audit evidence
 * is never silently destroyed (roadmap 8.13 #10).
 */
@Component
public class ImsTrashPurgeGuard implements TrashPurgeGuard {

    private final ImsDocumentLinkRepository documentLinkRepository;
    private final ImsControlledDocumentRepository controlledDocumentRepository;
    private final ImsDocumentRevisionRepository documentRevisionRepository;
    private final ImsFormTemplateVersionRepository formTemplateVersionRepository;
    private final ImsFormSubmissionRepository formSubmissionRepository;

    public ImsTrashPurgeGuard(ImsDocumentLinkRepository documentLinkRepository,
                              ImsControlledDocumentRepository controlledDocumentRepository,
                              ImsDocumentRevisionRepository documentRevisionRepository,
                              ImsFormTemplateVersionRepository formTemplateVersionRepository,
                              ImsFormSubmissionRepository formSubmissionRepository) {
        this.documentLinkRepository = documentLinkRepository;
        this.controlledDocumentRepository = controlledDocumentRepository;
        this.documentRevisionRepository = documentRevisionRepository;
        this.formTemplateVersionRepository = formTemplateVersionRepository;
        this.formSubmissionRepository = formSubmissionRepository;
    }

    @Override
    public Optional<String> reasonFileCannotBePurged(int fileInfoId) {
        if (documentLinkRepository.existsByFileInfoId(fileInfoId)) {
            return Optional.of("referenced by an IMS document/evidence link");
        }
        if (controlledDocumentRepository.existsByFileInfoId(fileInfoId)) {
            return Optional.of("referenced by an IMS controlled document");
        }
        if (documentRevisionRepository.existsBySignedFileInfoId(fileInfoId)) {
            return Optional.of("referenced as an IMS signed controlled document");
        }
        if (formTemplateVersionRepository.existsByDocxFileInfoId(fileInfoId)) {
            return Optional.of("referenced as an IMS Word form template");
        }
        if (formSubmissionRepository.existsByGeneratedFileInfoId(fileInfoId)) {
            return Optional.of("referenced as an IMS generated form submission");
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> reasonRevisionCannotBePurged(int fileDetailsId) {
        if (documentLinkRepository.existsByFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as IMS audit/CAPA evidence");
        }
        if (documentRevisionRepository.existsByFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as an IMS controlled document revision");
        }
        if (documentRevisionRepository.existsBySignedFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as an IMS signed controlled document revision");
        }
        if (formTemplateVersionRepository.existsByDocxFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as an IMS Word form template version");
        }
        if (formSubmissionRepository.existsByGeneratedFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as an IMS generated form submission revision");
        }
        return Optional.empty();
    }
}

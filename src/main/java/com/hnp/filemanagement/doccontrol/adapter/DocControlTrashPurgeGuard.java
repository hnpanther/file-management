package com.hnp.filemanagement.doccontrol.adapter;

import com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentRepository;
import com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentRevisionRepository;
import com.hnp.filemanagement.trash.TrashPurgeGuard;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Prevents permanent purge from the recycle bin whenever a DMS file or revision is referenced by
 * controlled documents or their revisions (roadmap 8.15 DMS-INT-07).
 *
 * <p>Stays active even when {@code filemanagement.document-control.enabled=false} so an old controlled document
 * is never silently destroyed (roadmap 8.13 #10).
 */
@Component
public class DocControlTrashPurgeGuard implements TrashPurgeGuard {

    private final ControlledDocumentRepository controlledDocumentRepository;
    private final ControlledDocumentRevisionRepository documentRevisionRepository;

    public DocControlTrashPurgeGuard(ControlledDocumentRepository controlledDocumentRepository,
                                     ControlledDocumentRevisionRepository documentRevisionRepository) {
        this.controlledDocumentRepository = controlledDocumentRepository;
        this.documentRevisionRepository = documentRevisionRepository;
    }

    @Override
    public Optional<String> reasonFileCannotBePurged(int fileInfoId) {
        if (controlledDocumentRepository.existsByFileInfoId(fileInfoId)) {
            return Optional.of("referenced by a controlled document");
        }
        if (documentRevisionRepository.existsBySignedFileInfoId(fileInfoId)) {
            return Optional.of("referenced as a signed controlled document");
        }
        return Optional.empty();
    }

    @Override
    public Optional<String> reasonRevisionCannotBePurged(int fileDetailsId) {
        if (documentRevisionRepository.existsByFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as a controlled document revision");
        }
        if (documentRevisionRepository.existsBySignedFileDetailsId(fileDetailsId)) {
            return Optional.of("pinned as a signed controlled document revision");
        }
        return Optional.empty();
    }
}

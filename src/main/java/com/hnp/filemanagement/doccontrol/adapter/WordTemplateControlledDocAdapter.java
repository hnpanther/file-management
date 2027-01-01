package com.hnp.filemanagement.doccontrol.adapter;

import com.hnp.filemanagement.doccontrol.DocControlFeatureGuard;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.wordtemplate.domain.ControlledDocumentAttachmentHook;
import org.springframework.stereotype.Component;

/**
 * Bridges {@code wordtemplate} submissions into Document Control when the caller links a
 * controlled document and Document Control is enabled.
 */
@Component
public class WordTemplateControlledDocAdapter implements ControlledDocumentAttachmentHook {

    private final DocControlFeatureGuard featureGuard;
    private final ControlledDocumentService controlledDocumentService;

    public WordTemplateControlledDocAdapter(DocControlFeatureGuard featureGuard,
                                            ControlledDocumentService controlledDocumentService) {
        this.featureGuard = featureGuard;
        this.controlledDocumentService = controlledDocumentService;
    }

    @Override
    public void attachGeneratedRevision(int controlledDocumentId, int fileInfoId, int fileDetailsId,
                                        String changeSummary, int principalId) {
        featureGuard.requireEnabled();
        controlledDocumentService.attachGeneratedRevision(
                controlledDocumentId, fileInfoId, fileDetailsId, changeSummary, principalId);
    }
}

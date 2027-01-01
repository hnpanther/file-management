package com.hnp.filemanagement.wordtemplate.domain;

/**
 * Optional extension hook implemented by the Document Control module so that a generated Word
 * document can be attached as a controlled document revision when Document Control is enabled,
 * without coupling {@code wordtemplate} to {@code doccontrol}.
 */
public interface ControlledDocumentAttachmentHook {

    /** Attaches a generated DMS file revision to a controlled document if Document Control is active. */
    void attachGeneratedRevision(int controlledDocumentId, int fileInfoId, int fileDetailsId,
                                 String changeSummary, int principalId);
}

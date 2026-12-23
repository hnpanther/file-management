package com.hnp.filemanagement.ims.port;

import org.springframework.core.io.Resource;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Outbound port connecting the IMS bounded context to the Document Management System (DMS).
 *
 * <p>IMS domain services never depend on DMS repositories or entities directly; every document
 * lookup, access check, byte read, and generated-file storage call passes through this port.
 * Extracting IMS into an independent service later only requires swapping
 * {@code com.hnp.filemanagement.ims.adapter.DmsDocumentAdapter} with a REST/gRPC client.
 */
public interface ImsDocumentPort {

    /**
     * Metadata snapshot of a DMS file or revision visible to the caller.
     *
     * @param accessible false when the caller does not have read permission on the file's folder;
     *                   when false, {@code fileName}, {@code folderPath} and {@code downloadUrl} are null
     *                   so IMS never discloses restricted document metadata (roadmap 8.14 DOC-LINK).
     */
    record DocumentRef(
            Integer fileInfoId,
            Integer fileDetailsId,
            String fileName,
            Integer version,
            String extension,
            String folderPath,
            boolean inTrash,
            boolean accessible
    ) {}

    /** Result of storing a generated document (e.g., filled Word template or issued audit report) in DMS. */
    record StoredDocument(int fileInfoId, int fileDetailsId, String fileName, int version) {}

    /** A controlled document revision to send: its bytes are read from the storage as they go out. */
    record DownloadedDocument(String fileName, String contentType, Resource content) {}

    /**
     * Verifies that the given file (and optional revision belonging to it) exists and is readable by
     * {@code principalId}, throwing an appropriate domain/access exception otherwise.
     */
    DocumentRef requireReadable(int fileInfoId, Integer fileDetailsId, int principalId);

    /**
     * Resolves a linked document for display to {@code principalId}. Never throws on missing folder
     * access — returns {@link DocumentRef#accessible()} = {@code false} with redacted fields instead.
     */
    DocumentRef resolveForViewer(Integer fileInfoId, Integer fileDetailsId, int principalId);

    /**
     * Resolves an IMS-managed controlled document revision for a viewer who already passed IMS scope
     * authorization (e.g. an org-unit member or assigned approver). If the file lives inside the
     * configured IMS root folder, IMS scope governs visibility; otherwise DMS folder access applies.
     */
    DocumentRef resolveControlledForViewer(Integer fileInfoId, Integer fileDetailsId, int principalId);

    /** Which stored file is asked about: a file, one revision of it, or both. */
    record FileKey(Integer fileInfoId, Integer fileDetailsId) {}

    /** {@link #resolveControlledForViewer} for every file of a page at once: the same statements for one or for fifty. */
    Map<FileKey, DocumentRef> resolveControlledForViewer(Collection<FileKey> files, int principalId);

    /** {@link #resolveForViewer} for every file of a page at once. */
    Map<FileKey, DocumentRef> resolveForViewer(Collection<FileKey> files, int principalId);

    /**
     * Downloads a controlled document revision after IMS scope has already been verified. If the file
     * is stored inside the configured IMS root folder, IMS scope authorizes the download; otherwise
     * standard DMS folder read access is required.
     */
    DownloadedDocument downloadControlledRevision(int fileDetailsId, int principalId);

    /**
     * The same bytes under the same rule as {@link #downloadControlledRevision}, for the application's own use - to
     * stamp or to fill, which needs them whole. Nobody received the file, so no download is recorded.
     *
     * @param maxBytes the most the caller can work on; a larger file is refused, not read
     */
    byte[] readControlledRevision(int fileDetailsId, int principalId, int maxBytes);

    /**
     * Stores a newly generated file (or adds a new version if a file with the same base name already
     * exists in {@code folderId}) through the DMS upload pipeline (write-access, quota, policy,
     * SHA-256, storage write journal, file history).
     */
    StoredDocument storeGeneratedFile(int folderId, String fileNameWithExt, String contentType,
                                      byte[] content, String description, int principalId);

    /** Refuses a file larger than the IMS takes, before it is read (roadmap 13.22). */
    void requireUploadSize(String fileName, long size);

    /**
     * Stores a file a person uploaded, as {@link #storeGeneratedFile} stores one the IMS made: only this one is
     * held to the size the IMS takes.
     */
    StoredDocument storeUploadedFile(int folderId, String fileNameWithExt, String contentType,
                                     ImsContent content, String description, int principalId);

    /** Stores a file in DMS with explicit control over whether it is hidden from DMS search while DRAFT. */
    StoredDocument storeGeneratedFile(int folderId, String fileNameWithExt, String contentType,
                                      byte[] content, String description, boolean hiddenFromSearch, int principalId);

    /** Sets or clears {@code file_info.search_hidden} (e.g. reveals a controlled document once published EFFECTIVE). */
    void setFileSearchHidden(int fileInfoId, boolean hidden);

    /** A draft upload creates a file, never a new version of an unrelated file with the same name. */
    StoredDocument storeNewDraft(int folderId, String name, String contentType, ImsContent content,
                                 String description, int principalId);

    /**
     * Only a private, single-revision draft of this name, used by nothing any more, may be retired - whoever uploaded
     * it: a draft handed over is its new author's to replace, and the caller has checked that they are.
     */
    void retireDraft(int folderId, String baseName, int fileDetailsId, int principalId);

    /** Lists readable files matching a search term (empty = recent readable files) for link pickers. */
    List<DocumentRef> listReadableFiles(String query, int principalId, int limit);

    /** Resolves folder display label if readable, empty otherwise. */
    Optional<String> folderLabelIfReadable(int folderId, int principalId);

    /** Returns the dedicated top-level IMS folder configured by the administrator in General Settings, if any. */
    Optional<Integer> configuredImsRootFolderId();

    /**
     * Returns the configured IMS root folder id, or throws an {@code InvalidDataException} instructing
     * the user to contact the system administrator to configure it in General Settings.
     */
    int requireImsRootFolderId();

    /**
     * Resolves or creates a child subfolder (e.g. {@code Audit-Reports}, {@code Controlled-Documents},
     * {@code Forms}) directly under the configured IMS root folder, returning empty when no IMS root
     * folder is configured.
     */
    Optional<Integer> ensureImsSubfolder(String subfolderName, int principalId);

    /**
     * Resolves or creates a hierarchical folder path under the configured IMS root folder
     * (e.g. {@code Home / IMS / Engineering / Maintenance}), returning empty when no IMS root is set.
     */
    Optional<Integer> ensureImsHierarchy(List<String> segments, int principalId);
}

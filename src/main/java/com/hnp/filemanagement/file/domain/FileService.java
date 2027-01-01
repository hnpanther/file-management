package com.hnp.filemanagement.file.domain;

import java.util.Objects;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.security.RequestAuthority;
import com.hnp.filemanagement.form.MetadataForms;
import com.hnp.filemanagement.retention.RetentionProtection;
import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderClassLock;
import com.hnp.filemanagement.folder.domain.FolderQuotaService;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.S3Address;
import com.hnp.filemanagement.folder.domain.TagMirrorService;
import com.hnp.filemanagement.storage.StorageLayout;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.shared.web.ExternalId;
import com.hnp.filemanagement.shared.web.PageRequests;
import com.hnp.filemanagement.shared.web.PageResponse;
import java.io.IOException;
import com.hnp.filemanagement.storage.BlobStore;
import com.hnp.filemanagement.storage.StorageKey;
import com.hnp.filemanagement.storage.StorageWriter;
import com.hnp.filemanagement.content.ContentQueue;
import com.hnp.filemanagement.trash.Trash;
import com.hnp.filemanagement.folder.domain.Bin;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import jakarta.persistence.EntityManager;
import com.hnp.filemanagement.storage.StoredBlob;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.file.persistence.FileShareLinkRepository;
import com.hnp.filemanagement.identity.domain.ApiKey;
import com.hnp.filemanagement.identity.persistence.ApiKeyRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.ActingApiKey;
import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.shared.util.SearchTerms;
import com.hnp.filemanagement.shared.validation.ValidationUtil;
import org.springframework.core.io.Resource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import com.hnp.filemanagement.shared.metadata.MetadataDocument;
import com.hnp.filemanagement.shared.metadata.MetadataRules;

/**
 * Files and their versions — the core of the application.
 *
 * <p>The vocabulary matters when reading this class:
 *
 * <ul>
 *   <li>a {@code FileInfo} is the logical file: one name, one folder;</li>
 *   <li>a {@code FileDetails} is one stored revision, identified by version <em>and</em> extension,
 *       so {@code report.pdf} and {@code report.docx} can both be version 2;</li>
 *   <li>{@code lastVersion} on the parent is a denormalised {@code MAX(version)}, kept so the list
 *       pages need no aggregate.</li>
 * </ul>
 *
 * <h2>The three upload paths</h2>
 *
 * <p>An upload is a new file, a new format of an existing version, or a new version, decided by
 * what already exists. All three build a {@code FileDetails} from the same fields, which is why
 * they now share {@link #newFileDetails}; they previously repeated twenty lines each, and had
 * already drifted — two of them derived {@code relativePath} from the sub-category reached through
 * the tag, the third from the file's own sub-category column.
 *
 * <h2>Two traps this class exists around</h2>
 *
 * <p><b>Never {@code save()} a managed parent to persist a new child.</b> Spring Data's
 * {@code save()} on an entity that already has an id is a {@code merge}, and merging a parent whose
 * collection holds a transient child inserts a <em>copy</em> of that child — which surfaced as a
 * unique-key violation on {@code hash_id} (now {@code external_id}). The child is persisted
 * directly, before being linked.
 *
 * <p><b>Never put an entity in a log line or a message.</b> {@code FileInfo} and {@code FileDetails}
 * are bidirectional; {@link com.hnp.filemanagement.shared.domain.AbstractEntity} now makes
 * {@code toString()} safe, but the habit of logging ids is what keeps it cheap.
 *
 * <h2>What is still not atomic</h2>
 *
 * <p>The disk write is not enlisted in the transaction. A commit that fails after the bytes are
 * written leaves an orphan file; a delete that fails after the directory walk leaves a row pointing
 * at bytes that are gone. Both are issue 3, closed in Phase 2 by a storage port that can stage and
 * compensate.
 *
 * <h2>Two ids for everything a client names</h2>
 *
 * <p>A file and a revision each have their number and an {@code externalId}, a random UUID
 * (issue 7, V2.16). The v1 API accepts either wherever it takes an id ({@link #fileInfoIdOf},
 * {@link #fileDetailsIdOf}) and answers both; the pages keep the numbers.
 */
@Service
@Transactional(readOnly = true)
public class FileService {

    /** A file is active at 0 and disabled at -1; nothing else is a valid state. */
    private static final Logger logger = LoggerFactory.getLogger(FileService.class);

    private static final int STATE_ACTIVE = 0;

    /**
     * Newest first, and among rows written in the same second - {@code created_at} keeps whole
     * seconds - the later id first. Without the id the order of such rows is whatever the plan
     * produces, and it need not be the same for page 1 and page 2: a file could be shown twice and
     * its neighbour never (issue 95).
     */
    static final Sort NEWEST_FIRST = Sort.by("createdAt").descending().and(Sort.by("id").descending());
    private static final int STATE_DISABLED = -1;


    /**
     * {@link #createNewFile}'s visibility: listed on the public files page and downloadable from it
     * - by visitors too, when that page is open to them.
     */
    public static final int PUBLIC = 1;

    /**
     * {@link #createNewFile}'s visibility: reachable only by whoever the permissions and the folder
     * grants let in. What every upload is unless it asks to be public.
     */
    public static final int PRIVATE = 0;

    private final RetentionProtection retention;
    private final FileMetrics fileMetrics;
    private final FileInfoRepository fileInfoRepository;
    private final FileDetailsRepository fileDetailsRepository;
    private final UserRepository userRepository;
    private final BlobStore blobStore;
    private final StorageWriter storageWriter;
    private final ActionHistoryService actionHistoryService;
    private final FolderAccessService folderAccessService;
    private final FolderClassLock folderClassLock;
    private final UploadPolicyService uploadPolicyService;
    private final TagMirrorService tagMirrorService;
    private final FolderService folderService;
    private final FolderQuotaService folderQuotaService;
    private final FileShareLinkRepository fileShareLinkRepository;
    private final ApiKeyRepository apiKeyRepository;
    private final FileHistoryService fileHistoryService;
    private final MetadataRules metadataRules;
    private final MetadataForms metadataForms;
    private final ContentQueue contentQueue;
    private final Trash trash;
    private final FileLockService fileLockService;
    private final com.hnp.filemanagement.webhook.FolderWebhookService folderWebhookService;
    private final EntityManager entityManager;
    private final ObsoleteRevisions obsoleteRevisions;
    private final FolderRepository folderRepository;
    private final FileNameLock fileNameLock;
    /** What a download reads of the database, on its own. */
    private final TransactionTemplate rows;

    public FileService(FileInfoRepository fileInfoRepository,
                       FileDetailsRepository fileDetailsRepository,
                       UserRepository userRepository,
                       BlobStore blobStore,
                       StorageWriter storageWriter,
                       ActionHistoryService actionHistoryService,
                       FolderAccessService folderAccessService,
                       FolderClassLock folderClassLock,
                       TagMirrorService tagMirrorService,
                       UploadPolicyService uploadPolicyService,
                       FolderService folderService,
                       FolderQuotaService folderQuotaService,
                       FileShareLinkRepository fileShareLinkRepository,
                       ApiKeyRepository apiKeyRepository,
                       FileHistoryService fileHistoryService,
                       MetadataRules metadataRules,
                       MetadataForms metadataForms,
                       ContentQueue contentQueue,
                       Trash trash,
                       FileLockService fileLockService,
                       com.hnp.filemanagement.webhook.FolderWebhookService folderWebhookService,
                       EntityManager entityManager,
                       ObsoleteRevisions obsoleteRevisions,
                       RetentionProtection retention,
                       FileMetrics fileMetrics,
                       FolderRepository folderRepository, FileNameLock fileNameLock,
                       PlatformTransactionManager transactionManager) {
        this.rows = new TransactionTemplate(transactionManager);
        this.rows.setReadOnly(true);
        this.fileNameLock = fileNameLock;
        this.retention = retention;
        this.fileMetrics = fileMetrics;
        this.fileInfoRepository = fileInfoRepository;
        this.fileDetailsRepository = fileDetailsRepository;
        this.userRepository = userRepository;
        this.blobStore = blobStore;
        this.storageWriter = storageWriter;
        this.actionHistoryService = actionHistoryService;
        this.folderAccessService = folderAccessService;
        this.folderClassLock = folderClassLock;
        this.uploadPolicyService = uploadPolicyService;
        this.folderService = folderService;
        this.tagMirrorService = tagMirrorService;
        this.folderQuotaService = folderQuotaService;
        this.fileShareLinkRepository = fileShareLinkRepository;
        this.apiKeyRepository = apiKeyRepository;
        this.fileHistoryService = fileHistoryService;
        this.metadataRules = metadataRules;
        this.metadataForms = metadataForms;
        this.contentQueue = contentQueue;
        this.trash = trash;
        this.fileLockService = fileLockService;
        this.folderWebhookService = folderWebhookService;
        this.entityManager = entityManager;
        this.obsoleteRevisions = obsoleteRevisions;
        this.folderRepository = folderRepository;
    }

    // ------------------------------------------------------------------ upload

    /**
     * An upload's {@code public-file} parameter, read the one way the form and the v1 API both read
     * it: public only when it says so - {@code 1} or {@code true} - and private otherwise, absent
     * included. An unrecognised value is private rather than an error: that is the safe reading of
     * an unclear request, and it cannot start failing an integration that has always sent
     * something odd. Before 1.7.0 the API read it the other way round - public unless {@code 0}.
     */
    public static int visibilityOf(String publicFileParameter) {
        if (publicFileParameter == null) {
            return PRIVATE;
        }
        String value = publicFileParameter.trim();
        return "1".equals(value) || "true".equalsIgnoreCase(value) ? PUBLIC : PRIVATE;
    }

    /**
     * Stores a file that does not exist yet, as version 1.
     *
     * @param publicFile {@link #PUBLIC} to list it on the public files page, anything else
     *                   ({@link #PRIVATE}) to keep it to those the permissions and grants let in
     */
    @Transactional
    public FileDetailsDTO createNewFile(FileInfoDTO fileInfoDTO, int principalId, int publicFile) {
        return createNewFileInternal(fileInfoDTO, principalId, publicFile, true);
    }

    /**
     * Stores a new file inside a module-managed folder (such as the configured IMS root folder)
     * where module-level authorization governs access so users do not need DMS Explorer folder grants.
     */
    @Transactional
    public FileDetailsDTO createNewFileManaged(FileInfoDTO fileInfoDTO, int principalId, int publicFile) {
        return createNewFileInternal(fileInfoDTO, principalId, publicFile, false);
    }

    private FileDetailsDTO createNewFileInternal(FileInfoDTO fileInfoDTO, int principalId, int publicFile,
                                                 boolean checkFolderAccess) {

        MultipartFile multipartFile = fileInfoDTO.getMultipartFile();
        String originalFilename = requireStorableName(multipartFile);

        String name = FileNames.withoutExtension(originalFilename);
        String extension = getFileExtension(originalFilename);

        // Where the file goes: a folder, named by its id - the one addressing there is since
        // Phase 7 step 4. Resolved first, then the access check, on the folder's own path.
        Folder folder = targetFolderOf(fileInfoDTO);
        if (checkFolderAccess) {
            folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), folder);
        }

        // Names are unique per folder, compared by their folded key (SearchKey): a name that differs
        // from one already there only by the half-space, the digits' script or case is the same
        // name. Asked with the name held (FileNameLock): of two first uploads at once the second is refused here.
        fileNameLock.hold(folder.getId(), SearchKey.of(name, SearchKey.NAME_LENGTH));
        if (isDuplicate(name, folder.getId())) {
            throw new DuplicateResourceException("file with name=" + name + " already exists in folder id=" + folder.getId());
        }

        String description = fileInfoDTO.getDescription() == null ? "" : fileInfoDTO.getDescription();

        FileInfo fileInfo = new FileInfo();
        fileInfo.setExternalId(newExternalId());
        fileInfo.setFileName(name);
        fileInfo.setCodeName(name);
        fileInfo.setFileNameDescription(name);
        fileInfo.setDescription(description);
        fileInfo.setEnabled(1);
        fileInfo.setState(publicFile == PUBLIC ? STATE_ACTIVE : STATE_DISABLED);
        fileInfo.setLastVersion(1);
        fileInfo.setCreatedBy(userRepository.getReferenceById(principalId));
        fileInfo.setCreatedByApiKey(actingApiKey());
        fileInfo.setFolder(folder);
        tagMirrorService.retag(fileInfo);

        // Everything that can refuse the upload is asked before the first insert, so that a
        // refused upload inserts nothing - newFileDetails asks the same questions again, which
        // is cheap. (In a caller-managed transaction, such as a test's, an insert made before a
        // refusal would stay visible after it.)
        uploadPolicyService.requireAllowed(principalId, multipartFile);
        ContentTypes.detect(multipartFile);
        folderQuotaService.requireRoom(folder, multipartFile.getSize());
        Optional<MetadataDocument> metadata = metadataForms.accept(metadataForms.ofFilesIn(folder.getId()),
                metadataRules.parse(fileInfoDTO.getMetadata()), checkFolderAccess && mayBeAskedAgain());

        // The parent first, on its own: its id names the directory the revisions live under
        // (StorageLayout), and IDENTITY assigns it only at insert. Transient here, so this is a persist.
        fileInfoRepository.save(fileInfo);

        FileDetails fileDetails = newFileDetails(fileInfo, multipartFile, 1, "V1", description, principalId, true);
        fileDetails.setMetadata(MetadataDocument.columnOf(metadata));
        fileInfo.addFileDetails(fileDetails);
        // Saved explicitly rather than left to the cascade, because the audit row below needs
        // the generated id - and never through save(parent), which on a managed parent is a
        // merge that inserts a copy of the child (the class comment).
        fileDetailsRepository.save(fileDetails);

        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, fileInfo.getId(), ActionEnum.CREATE, principalId,
                "CREATE NEW FILE_INFO", "CREATE NEW FILE_INFO");
        fileHistoryService.recordWithMetadata(FileEvent.FILE_UPLOADED, fileDetails, null, null,
                fileDetails.getMetadata(), principalId);
        actionHistoryService.saveActionHistory(EntityEnum.FileDetails, fileDetails.getId(), ActionEnum.CREATE,
                principalId, "CREATE NEW FILE_DETAILS", "CREATE NEW FILE_DETAILS");

        store(fileDetails, multipartFile, folder, checkFolderAccess, true, principalId);
        folderWebhookService.triggerForUploadedRevision(fileInfo, fileDetails, principalId, true);

        return FileMapper.toDto(fileDetails);
    }

    /**
     * Whether whoever sends this file can be told that its metadata does not fit the folder's form, and send it again: a
     * person on a page, a program on v1. An S3 client, Windows saving to the network drive and v2 cannot - a refusal there
     * is a file lost - so theirs is stored as it is, and listed.
     */
    private static boolean mayBeAskedAgain() {
        UploadChannel channel = UploadChannel.current();
        return channel != UploadChannel.S3 && channel != UploadChannel.DAV && channel != UploadChannel.API_V2;
    }

    /**
     * What the upload form shows when it was opened on a folder: the folder and the folders above
     * it (roadmap 7.2 step 5). Refused - the same way the upload itself would refuse - for a
     * folder that cannot hold documents or that the person may not write into, so the form never
     * promises a target the submit would reject.
     */
    @Transactional(readOnly = true)
    public FileInfoDTO uploadTargetOf(int folderId, int principalId) {
        Folder folder = folderService.requireWithTagGroup(folderId);
        requireHoldsFiles(folder);
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), folder);

        FileInfoDTO target = new FileInfoDTO();
        target.setFolderId(folder.getId());
        FileMapper.placeIn(target, folderService.ancestryOf(folder));
        return target;
    }

    /**
     * The folder a new file is filed into, named by {@code folderId}: any folder but the root.
     * The taxonomy triple that v1 accepted alongside it until Phase 7 step 4 is gone; a request
     * without a {@code folderId} is a 400 that says so.
     */
    private Folder targetFolderOf(FileInfoDTO fileInfoDTO) {
        if (fileInfoDTO.getFolderId() == null) {
            throw new InvalidDataException("no target: send folderId (the id of the folder)", "upload.invalid.noFolder");
        }
        Folder folder = folderService.requireWithTagGroup(fileInfoDTO.getFolderId());
        requireHoldsFiles(folder);
        return folder;
    }

    private static void requireHoldsFiles(Folder folder) {
        if (!FolderService.canHoldFiles(folder)) {
            throw new InvalidDataException("folder id=" + folder.getId() + " is the " + folder.getKind()
                    + "; a document is filed into a folder beneath it",
                    "upload.invalid.folderCannotHoldFiles", folder.getDisplayName());
        }
        if (FolderService.isContainer(folder)) {
            // Its class keeps files in its subfolders (roadmap Phase 14) - on the web, v1, v2, S3 and a move alike.
            throw new InvalidDataException("folder id=" + folder.getId() + " is of a container class (id="
                    + folder.getFolderClass().getId() + "); a document is filed into a folder beneath it",
                    "upload.invalid.folderIsContainer", folder.getDisplayName(), folder.getFolderClass().getTitle());
        }
    }

    /**
     * The name the upload came with, if it can be stored: a safe path segment with an extension
     * ({@link ValidationUtil#checkCorrectFileName}) that fits every destination column (issue 195).
     * "No file chosen", an unsafe name, and an over-long name or extension are told apart, because
     * they are fixed in different ways.
     */
    private static String requireStorableName(MultipartFile multipartFile) {
        String originalFilename = multipartFile == null ? null : multipartFile.getOriginalFilename();
        if (originalFilename == null || originalFilename.isBlank()) {
            throw new InvalidDataException("no file was sent", "upload.invalid.noFile");
        }
        if (!ValidationUtil.checkCorrectFileName(originalFilename)) {
            throw new InvalidDataException("invalid file name (a separator, a forbidden character, or no extension)="
                    + originalFilename, "upload.invalid.name", originalFilename);
        }
        if (originalFilename.length() > ValidationUtil.MAX_FILE_NAME_LENGTH) {
            throw new InvalidDataException("file name exceeds maximum length (" + ValidationUtil.MAX_FILE_NAME_LENGTH
                    + "): length=" + originalFilename.length(),
                    "upload.invalid.nameTooLong", ValidationUtil.MAX_FILE_NAME_LENGTH);
        }
        String extension = getFileExtension(originalFilename);
        if (extension.length() > ValidationUtil.MAX_EXTENSION_LENGTH) {
            throw new InvalidDataException("file extension exceeds maximum length (" + ValidationUtil.MAX_EXTENSION_LENGTH
                    + "): length=" + extension.length(),
                    "upload.invalid.extensionTooLong", ValidationUtil.MAX_EXTENSION_LENGTH);
        }
        return originalFilename;
    }

    /**
     * Adds a format to an existing version, or a whole new version, to a file that already exists.
     *
     * @param fileUploadDTO {@code type} selects the path: {@code "format"} or {@code "version"}
     */
    @Transactional
    public void createNewFileDetails(FileUploadDTO fileUploadDTO, int principalId) {
        createNewFileDetailsInternal(fileUploadDTO, principalId, true);
    }

    /**
     * Adds a new version/format to a file inside a module-managed folder (such as the configured IMS root
     * folder) where module-level authorization governs access instead of DMS Explorer folder grants.
     */
    @Transactional
    public void createNewFileDetailsManaged(FileUploadDTO fileUploadDTO, int principalId) {
        createNewFileDetailsInternal(fileUploadDTO, principalId, false);
    }

    private void createNewFileDetailsInternal(FileUploadDTO fileUploadDTO, int principalId,
                                              boolean checkFolderAccess) {

        // Held before it is read: two versions of one file come one after the other, and a file deleted meanwhile is
        // not there (issue 163).
        int fileId = fileUploadDTO.getFileId();
        FileInfo fileInfo = ReadAfterLock.file(entityManager, fileId,
                requireLive(fileInfoRepository.lockForChange(fileId), fileId), () -> getFileInfoWithFileDetails(fileId));

        // Both branches below - a new format and a new version - write into the folder this file
        // already sits in, so one check covers them - and it is the file's own folder that is
        // asked (roadmap 7.2 step 3), not the folder its tag happens to mirror.
        if (checkFolderAccess) {
            folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), fileInfo);
        }
        fileLockService.requireNotLockedByOther(fileInfo, principalId);

        MultipartFile multipartFile = fileUploadDTO.getMultipartFile();
        String originalFilename = requireStorableName(multipartFile);
        // A new version or format adds its bytes under the file's folder: any quota above must
        // have room, asked before anything is written (roadmap 10.4).
        folderQuotaService.requireRoom(fileInfo.getFolder(), multipartFile.getSize());

        String type = fileUploadDTO.getType();
        if (!"format".equals(type) && !"version".equals(type)) {
            // Silently doing nothing was the old behaviour, which made a typo in the form look
            // like a successful upload that stored nothing.
            throw new InvalidDataException("unknown upload type=" + type);
        }

        int version = fileUploadDTO.getVersion();
        // Resolve and verify the format reference revision BEFORE reading or inheriting metadata so
        // a bad or foreign fileDetailsId is refused before any write, and a new format inherits the
        // selected revision's own metadata rather than the file's newest revision (issue 194).
        FileDetails reference = null;
        if ("format".equals(type)) {
            if (version > fileInfo.getLastVersion()) {
                throw new InvalidDataException("wrong version for new format, requested version="
                        + version + ", last version=" + fileInfo.getLastVersion());
            }
            Integer referenceId = fileUploadDTO.getFileDetailsId();
            if (referenceId == null) {
                throw new InvalidDataException("invalid fileDetailsId=null");
            }
            reference = fileDetailsRepository.findByIdAndFileInfoId(referenceId, fileInfo.getId())
                    .orElseThrow(() -> new InvalidDataException("invalid fileDetailsId=" + referenceId));
            if (!reference.getVersion().equals(version)) {
                throw new InvalidDataException("invalid fileDetailsId, version not same");
            }
        }

        // Checked before anything is written; none sent, the reference revision's document carries on
        // for a new format and the newest revision's for a new version - unless the route says a
        // revision carries its own whole (the S3 surface).
        Optional<MetadataDocument> sent = metadataRules.parse(fileUploadDTO.getMetadata());
        Optional<MetadataDocument> inherited = reference != null
                ? MetadataDocument.ofStored(reference.getMetadata())
                : newestRevisionOf(fileInfo).flatMap(newest -> MetadataDocument.ofStored(newest.getMetadata()));
        Optional<MetadataDocument> document = sent.isPresent() || !fileUploadDTO.isInheritMetadata() ? sent : inherited;
        String metadata = MetadataDocument.columnOf(metadataForms.accept(metadataForms.ofFilesIn(fileInfo.getFolder().getId()),
                document, checkFolderAccess && mayBeAskedAgain()));

        String name = FileNames.withoutExtension(originalFilename);
        String extension = getFileExtension(originalFilename);

        // A version of a file has to carry that file's name: the stored name is derived from it.
        if (!fileInfo.getFileName().equals(fileUploadDTO.getFileName()) || !fileInfo.getFileName().equals(name)) {
            throw new InvalidDataException("file name not correct, fileName=" + fileUploadDTO.getFileNameWithoutExtension()
                    + " should be=" + fileInfo.getFileName(),
                    "upload.invalid.versionName", originalFilename, fileInfo.getFileName());
        }

        FileDetails created = "format".equals(type)
                ? createNewFormatFileDetails(fileUploadDTO, fileInfo, reference, extension, metadata, principalId)
                : createNewVersionFileDetails(fileUploadDTO, fileInfo, metadata, principalId);

        // The bytes go where the row says they go. Rebuilding the path here from the taxonomy would
        // be a second expression for one thing, and the two would eventually disagree.
        store(created, multipartFile, fileInfo.getFolder(), checkFolderAccess, false, principalId);
        folderWebhookService.triggerForUploadedRevision(fileInfo, created, principalId, false);

        // If the uploader holds the check-out lock and requested auto-release, check in atomically.
        if (fileUploadDTO.isReleaseLock()) {
            fileLockService.autoCheckInIfHolder(fileInfo, principalId);
        }
    }

    private FileDetails createNewFormatFileDetails(FileUploadDTO fileUploadDTO, FileInfo fileInfo,
                                                   FileDetails sample, String extension, String metadata,
                                                   int principalId) {

        int version = fileUploadDTO.getVersion();
        if (fileDetailsRepository.existsByFileInfoAndVersionAndFormat(fileInfo.getId(), version, extension)) {
            throw new DuplicateResourceException(
                    "fileDetails with same version and format exists. version=" + version + ", format=" + extension);
        }

        // The sample is an already-verified revision of this file at the same version; it supplies
        // the version name so every format of one version is labelled identically.
        FileDetails created = persistNewVersionRow(fileInfo, fileUploadDTO, version, sample.getVersionName(), metadata,
                principalId);
        fileHistoryService.recordWithMetadata(FileEvent.FORMAT_ADDED, created, null, null, created.getMetadata(), principalId);
        return created;
    }

    private FileDetails createNewVersionFileDetails(FileUploadDTO fileUploadDTO, FileInfo fileInfo, String metadata,
                                                    int principalId) {

        int version = fileUploadDTO.getVersion();
        if (version != fileInfo.getLastVersion() + 1) {
            throw new InvalidDataException("wrong version for create new version, requested version="
                    + version + ", last version=" + fileInfo.getLastVersion());
        }

        FileDetails created = persistNewVersionRow(fileInfo, fileUploadDTO, version, "V" + version, metadata, principalId);

        // The parent is managed, so the dirty check writes this - it needs no save(), and calling
        // one here is what used to merge a copy of the new child into the database.
        fileInfo.setLastVersion(version);
        fileHistoryService.recordWithMetadata(FileEvent.VERSION_ADDED, created, null, null, created.getMetadata(), principalId);
        return created;
    }

    private FileDetails persistNewVersionRow(FileInfo fileInfo, FileUploadDTO fileUploadDTO, int version,
                                             String versionName, String metadata, int principalId) {

        // Under the file's id directory in the current layout, whatever its first revision's: a file
        // stored before 2.10.0 then holds revisions of two layouts, and the deletes read each
        // revision's place off its own key (StorageLayout.fileDirectoryOf).
        FileDetails fileDetails = newFileDetails(fileInfo, fileUploadDTO.getMultipartFile(),
                version, versionName, fileUploadDTO.getFileDetailsDescription(), principalId, false);
        fileDetails.setMetadata(metadata);

        fileInfo.addFileDetails(fileDetails);
        // Saved explicitly rather than left to the cascade, because the audit row below needs the
        // generated id and IDENTITY assigns it only at insert.
        fileDetailsRepository.save(fileDetails);

        actionHistoryService.saveActionHistory(EntityEnum.FileDetails, fileDetails.getId(), ActionEnum.CREATE,
                principalId, "CREATE NEW FILE_DETAILS", "CREATE NEW FILE_DETAILS");

        return fileDetails;
    }

    /**
     * Builds one stored revision. Every field that all three upload paths share is set here, which
     * is the point: they used to set them separately and disagree about two of them.
     *
     * @param initialCreation {@code true} only when creating the file and its first revision together
     *                        using the already-authorised initial publication decision; {@code false}
     *                        for every subsequent format (including version 1) and new version (issue 183)
     */
    private FileDetails newFileDetails(FileInfo fileInfo, MultipartFile multipartFile, int version,
                                       String versionName, String description, int principalId,
                                       boolean initialCreation) {

        // The policy first - is this kind allowed for this principal, and is the file small
        // enough - then the bytes. Every route that stores a file passes through here.
        uploadPolicyService.requireAllowed(principalId, multipartFile);

        String originalFilename = multipartFile.getOriginalFilename();
        // The id a client may use in place of the number - and the name of the stored object; the
        // checksum is set once the bytes are written (store), from what the store actually wrote.
        String externalId = newExternalId();
        String extension = getFileExtension(originalFilename);
        // files/{shard}/{file id}/rev/v{n}/{external id}.{ext}: nothing a person wrote, the
        // extension in lower case (StorageLayout, roadmap 12.5) - recorded beside the bytes and
        // never rebuilt (roadmap 7.1). The row keeps the name and the extension as they were typed.
        String storageKey = StorageLayout.keyFor(fileInfo.getId(), version, externalId, extension);

        FileDetails fileDetails = new FileDetails();
        fileDetails.setFileName(originalFilename);
        fileDetails.setExternalId(externalId);
        fileDetails.setFileExtension(extension);
        // Judged from the extension and the bytes, never taken from the client (issue 12). This is
        // the enforcement: every route that stores a file - form, v1, v2 - passes through here.
        fileDetails.setContentType(ContentTypes.detect(multipartFile));
        fileDetails.setDescription(description == null ? "" : description);
        fileDetails.setStorageKey(storageKey);
        fileDetails.setFileSize(multipartFile.getSize());
        fileDetails.setVersion(version);
        fileDetails.setVersionName(versionName);
        fileDetails.setEnabled(1);
        // Any subsequent format (including on version 1) or version of a public file would be public
        // at once: whoever may not publish leaves it unpublished, and the public goes on with the
        // previously published revision (issues 152, 183). Initial creation already authorised visibility.
        boolean publishes = !initialCreation && Objects.equals(fileInfo.getState(), STATE_ACTIVE);
        fileDetails.setState(!publishes || RequestAuthority.holdsAny(PermissionEnum.REST_CHANGE_FILE_INFO_STATE,
                PermissionEnum.REST_CHANGE_STATE_FILE_DETAILS, PermissionEnum.API_PUBLISH_FILE)
                ? STATE_ACTIVE : STATE_DISABLED);
        fileDetails.setCreatedBy(userRepository.getReferenceById(principalId));
        fileDetails.setCreatedByApiKey(actingApiKey());
        return fileDetails;
    }

    /**
     * A file's newest revision - the highest version, the last made of it: the one whose metadata is
     * the file's current (roadmap 12.2), as on the file page.
     */
    static Optional<FileDetails> newestRevisionOf(FileInfo fileInfo) {
        return fileInfo.getFileDetailsList().stream()
                .max(java.util.Comparator.comparing(FileDetails::getVersion).thenComparing(FileDetails::getId));
    }

    /**
     * The key the current request acts with, as a reference to set on a new row, or null for a
     * person. Every file and every revision is created in {@link #createNewFile} and
     * {@link #newFileDetails} - the form, v1 and v2 alike - so these two are the whole of it.
     */
    private ApiKey actingApiKey() {
        Integer apiKeyId = ActingApiKey.currentId();
        return apiKeyId == null ? null : apiKeyRepository.getReferenceById(apiKeyId);
    }

    // ------------------------------------------------------------------ mutation

    /**
     * Changes a file's description.
     *
     * <p>This was not transactional. Its two writes — the row and the audit line — were separate
     * transactions, so a failure between them left a change with no record of it, and the read that
     * loaded the entity happened outside any transaction at all.
     */
    @Transactional
    public void updateFileInfoDescription(int id, String description, int principalId) {

        if (description == null || description.isEmpty()) {
            throw new InvalidDataException("description of file info can not be empty");
        }

        FileInfo fileInfo = lockForChange(id);
        // A write to the file, judged like one (issue 90): on its own folder, failing closed.
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), fileInfo);
        fileLockService.requireNotLockedByOther(fileInfo, principalId);
        fileInfo.setDescription(description);
        fileInfo.setUpdatedBy(userRepository.getReferenceById(principalId));

        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, id, ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE FILE_INFO", "Update File info, new description=" + description);
        fileHistoryService.record(FileEvent.DESCRIPTION_CHANGED, fileInfo, description, principalId);
    }

    /**
     * Moves a file into another folder. A metadata change only: the file's versions are stored
     * under its own id, read off the stored key, so no byte and no key moves and nothing is left
     * behind in the folder it came from - the same rule as moving a folder. The tags follow the
     * new chain. Needs
     * write access on the folder the file leaves and on the one it enters; refused into the root
     * and onto a name that folder already holds.
     */
    @Transactional
    public void moveFile(int fileInfoId, int targetFolderId, int principalId) {
        // Take FolderClassLock before row locks so concurrent holds, retention rule changes, and
        // folder moves serialise cleanly with the retention and path checks below (issues 191, 193, 204).
        folderClassLock.shared();
        FileInfo fileInfo = lockForChange(fileInfoId);
        // Both, in the order of their ids: a delete of either comes before, and is seen, or after.
        java.util.stream.IntStream.of(fileInfo.getFolder().getId(), targetFolderId).sorted().distinct()
                .forEach(this::holdLiveFolder);
        Folder target = folderService.requireWithTagGroup(targetFolderId);
        requireHoldsFiles(target);
        if (fileInfo.getFolder().getId().equals(target.getId())) {
            return;
        }
        FolderAccess access = folderAccessService.accessFor(principalId);
        folderAccessService.requireWriteAccess(access, fileInfo);
        folderAccessService.requireWriteAccess(access, target);
        fileLockService.requireNotLockedByOther(fileInfo, principalId);
        retention.requireFileMayMoveTo(fileInfoId, target.getPath());
        fileNameLock.hold(target.getId(), SearchKey.of(fileInfo.getFileName(), SearchKey.NAME_LENGTH));
        if (isDuplicate(fileInfo.getFileName(), target.getId())) {
            throw new DuplicateResourceException("file with name=" + fileInfo.getFileName()
                    + " already exists in folder id=" + target.getId());
        }
        // Every revision's bytes arrive under the target: a quota above it that does not already
        // hold the file must have room (roadmap 10.4). Nothing on disk moves.
        folderQuotaService.requireRoom(target, fileDetailsRepository.sumSizeOf(fileInfoId), fileInfo.getFolder().getPath());

        Folder source = fileInfo.getFolder();
        int from = source.getId();
        // Where it was, as a person read it, before it is not there any more.
        String sourceTitle = fileHistoryService.titleOf(source);
        fileInfo.setFolder(target);
        fileInfo.setUpdatedBy(userRepository.getReferenceById(principalId));
        tagMirrorService.retag(fileInfo);
        // Whether its revisions are read for the search follows its new folder (2.16.0): one held back in
        // a folder switched off is queued here if this one reads, and one waiting is held back if it does
        // not. Written first, so the queue sees the file where it now is.
        fileInfoRepository.flush();
        contentQueue.settle(target.getPath(), fileInfoId);

        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, fileInfoId, ActionEnum.UPDATE_VALUES, principalId,
                "MOVE FILE_INFO", "MOVE file id=" + fileInfoId + " from folder id=" + from + " to folder id=" + targetFolderId);
        fileHistoryService.recordMove(fileInfo, target, source, sourceTitle, principalId);
    }

    @Transactional
    public void changeFileInfoState(int fileInfoId, int newState, int principalId) {

        requireValidState(newState);

        FileInfo fileInfo = lockForChange(fileInfoId);
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), fileInfo);
        fileLockService.requireNotLockedByOther(fileInfo, principalId);
        int oldState = fileInfo.getState();
        fileInfo.setState(newState);
        fileInfo.setUpdatedBy(userRepository.getReferenceById(principalId));

        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, fileInfoId, ActionEnum.UPDATE_CHANGE_STATE,
                principalId, "CHANGE STATE FILE_INFO", "Change state from " + oldState + " to " + newState);
        if (oldState != newState) {
            fileHistoryService.record(newState == STATE_ACTIVE ? FileEvent.FILE_PUBLISHED : FileEvent.FILE_UNPUBLISHED,
                    fileInfo, null, principalId);
        }
    }

    @Transactional
    public void changeFileDetailsState(int fileDetailsId, int newState, int principalId) {

        requireValidState(newState);

        fileDetailsRepository.findFileInfoIdOf(fileDetailsId).ifPresent(this::lockForChange);
        FileDetails fileDetails = fileDetailsRepository.findByIdWithFileInfo(fileDetailsId).orElseThrow(
                () -> new ResourceNotFoundException("file details with id=" + fileDetailsId + " not exists")
        );
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), fileDetails.getFileInfo());
        fileLockService.requireNotLockedByOther(fileDetails.getFileInfo(), principalId);
        int oldState = fileDetails.getState();
        fileDetails.setState(newState);
        fileDetails.setUpdatedBy(userRepository.getReferenceById(principalId));

        actionHistoryService.saveActionHistory(EntityEnum.FileDetails, fileDetailsId, ActionEnum.UPDATE_CHANGE_STATE,
                principalId, "CHANGE STATE FILE_DETAILS", "Change state from " + oldState + " to " + newState);
        if (oldState != newState) {
            fileHistoryService.record(newState == STATE_ACTIVE ? FileEvent.REVISION_PUBLISHED : FileEvent.REVISION_UNPUBLISHED,
                    fileDetails, null, principalId);
        }
    }

    /**
     * Deletes the file, every version of it: to the recycle bin (roadmap 13.1, {@link Trash}), from which it is
     * restored or purged - nothing is removed here, not a row and not a byte. Every way a file is deleted comes
     * here: the explorer, the file page, v1 and v2 (a file's last revision), an S3 client.
     *
     * @throws ResourceNotFoundException no such file, or one in the bin already
     */
    @Transactional
    public void deleteCompleteFileById(int id, int principalId) {
        deleteCompleteFileByIdInternal(id, principalId, true);
    }

    /**
     * Moves a draft file inside a module-managed folder (such as the configured IMS root folder) to
     * the recycle bin under module-level authorization rather than DMS Explorer folder grants.
     */
    @Transactional
    public void deleteCompleteFileByIdManaged(int id, int principalId) {
        deleteCompleteFileByIdInternal(id, principalId, false);
    }

    private void deleteCompleteFileByIdInternal(int id, int principalId, boolean checkFolderAccess) {
        FileInfo fileInfo = lockFile(id);
        // Removing a file is a write into its folder (issue 90), asked of the file as it is now that it is locked.
        if (checkFolderAccess) {
            folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), fileInfo);
        }
        fileLockService.requireNotLockedByOther(fileInfo, principalId);
        trash.binFile(fileInfo, principalId);
    }

    /**
     * The file, its row locked and read again, with its revisions: a delete of it, of one of its revisions, and a
     * second delete of either are one after the other, and the second finds the file where the first left it - in
     * the bin, a 404 - rather than as this transaction may have read it before.
     */
    private FileInfo lockFile(int id) {
        return ReadAfterLock.file(entityManager, id, requireLive(fileInfoRepository.lockAndReadFolderPath(id), id),
                () -> getFileInfoWithFileDetails(id));
    }

    /** The file, its row held for a change to it ({@code FileInfoRepository.lockForChange}) and then read. */
    private FileInfo lockForChange(int id) {
        return ReadAfterLock.file(entityManager, id, requireLive(fileInfoRepository.lockForChange(id), id),
                () -> getFileInfo(id));
    }

    /**
     * The file a folder holds under a name, held for a change and then read, with the name itself held where it holds
     * none yet: what a way in asks that stores "this name in this folder" - S3, the network drive, v2, the IMS - before
     * it decides between a new file and a version (issue 163).
     *
     * @param title the file's name, without an extension
     */
    @Transactional
    public Optional<FileInfo> holdNamed(int folderId, String title) {
        String searchName = SearchKey.of(title, SearchKey.NAME_LENGTH);
        fileNameLock.hold(folderId, searchName);
        return fileInfoRepository.findIdByFolderIdAndSearchName(folderId, searchName).map(this::holdForChange);
    }

    /** The file held for a change, and read with its revisions as committed now; one that is gone is a 404. */
    @Transactional
    public FileInfo holdForChange(int id) {
        return ReadAfterLock.file(entityManager, id, requireLive(fileInfoRepository.lockForChange(id), id),
                () -> getFileInfoWithFileDetails(id));
    }

    /** Refuses a file whose folder's path, as committed now, is not there or in the bin: it is gone. */
    private static String requireLive(Optional<String> folderPath, int id) {
        if (folderPath.isEmpty()) {
            throw new ResourceNotFoundException("file info with id=" + id + " not exists");
        }
        if (Bin.holds(folderPath.get())) {
            throw new ResourceNotFoundException("file info with id=" + id + " not exists (in the recycle bin)");
        }
        return folderPath.get();
    }

    /** Holds the folder a file is put into where it is, refusing one that went to the recycle bin meanwhile. */
    private void holdLiveFolder(int folderId) {
        String path = folderRepository.holdAndReadPath(folderId)
                .orElseThrow(() -> new ResourceNotFoundException("folder not found, id=" + folderId));
        if (Bin.holds(path)) {
            throw new ResourceNotFoundException("folder not found, id=" + folderId + " (in the recycle bin)");
        }
    }

    /**
     * The database half of removing a file for good: the file's rows, every version's, the tags, and
     * the audit row - and the answer to where its bytes are, for the caller to remove once it is
     * ready to. Since 2.18.0 only a purge of the recycle bin does this ({@code TrashPurge}): it removes
     * every file's rows and every folder first and the bytes of all of them last, so that a failure in
     * the database leaves the disk untouched.
     *
     * @return the directories on disk that are this file's alone, relative to {@code base-dir} -
     *         one, or two for a file stored before 2.10.0 that has revisions since; empty for a file
     *         with no stored revision, which has nothing on disk (the model does not produce one,
     *         but a row left half-written must not make its folder undeletable)
     * @throws IllegalStateException a revision whose key is of no known layout, or names another
     *                               file's place ({@link StorageLayout#fileDirectoryOf}) - before any
     *                               row is removed, so the file stays whole and the refusal is seen
     */
    @Transactional
    public List<String> deleteFileRows(int id, int principalId) {
        return deleteFileRows(id, principalId, null);
    }

    /**
     * {@link #deleteFileRows(int, int)}, as part of deleting a folder with everything under it.
     *
     * @param deletedWith the title of the folder being deleted, recorded in the file's history as
     *                    what took it with it; null for a file deleted on its own
     */
    @Transactional
    public List<String> deleteFileRows(int id, int principalId, String deletedWith) {
        FileInfo fileInfo = getFileInfoWithFileDetails(id);
        return deleteFileRows(fileInfo, principalId, FileEvent.FILE_DELETED, fileInfo.getFolder(), deletedWith);
    }

    /**
     * {@link #deleteFileRows(int, int)}, recording {@code event} at {@code recordAt} - the purge's
     * {@code FILE_PURGED}, at the folder the file was deleted from rather than the bin's.
     */
    @Transactional
    public List<String> deleteFileRows(int id, int principalId, FileEvent event, Folder recordAt, String detail) {
        return deleteFileRows(getFileInfoWithFileDetails(id), principalId, event, recordAt, detail);
    }

    private List<String> deleteFileRows(FileInfo fileInfo, int principalId, FileEvent event, Folder recordAt, String detail) {
        int id = fileInfo.getId();
        // The directories on disk that are this file's alone, read off every revision's stored key -
        // never rebuilt from folder names, nor from the file's name, which may differ from what was
        // written. Under an id-based layout that is the id directory itself (files/.../{id}), so
        // nothing of the file stays behind; under the old name-based one, the file's own
        // {category}/{subCategory}/{title} beneath a directory shared with its neighbours.
        List<String> addresses = fileInfo.getFileDetailsList().stream()
                .map(revision -> StorageLayout.fileDirectoryOf(revision.getStorageKey(), fileInfo.getId()))
                .distinct()
                .toList();

        // Recorded while the file is still whole: its name, its folder and its latest version are
        // what the history keeps of it once the rows are gone.
        FileDetails latest = fileInfo.getFileDetailsList().stream()
                .max(java.util.Comparator.comparing(FileDetails::getVersion).thenComparing(FileDetails::getId))
                .orElse(null);
        fileHistoryService.record(event, fileInfo, latest, recordAt, detail, principalId);

        // Share links to any of its revisions first (roadmap 10.5), then the file and its revisions.
        fileShareLinkRepository.deleteAll(fileShareLinkRepository.findByFileDetailsFileInfoId(id));
        fileInfoRepository.delete(fileInfo);

        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, id, ActionEnum.DELETE, principalId,
                "DELETE FILE_INFO", "Delete Complete File_Info");
        return addresses;
    }

    /**
     * Deletes one stored revision - to the recycle bin (roadmap 13.1); deleting the only one deletes the
     * whole file. The file's {@code lastVersion} is then the highest version it has left, as a delete always
     * made it: its latest is the one before, and the next upload takes the number again - a revision
     * restored later to a number taken meanwhile comes back as the next version ({@code TrashRestore}).
     */
    @Transactional
    public void deleteFileDetails(int fileInfoId, int fileDetailsId, int principalId) {
        deleteRevision(fileInfoId, fileDetailsId, principalId);
    }

    /**
     * The same delete, addressed by the version's id alone - which is unique on its own; the
     * file's id in the other form only keeps the URL parallel. This is the form an integration
     * keeps after Phase 7 step 4: nothing here touches the taxonomy.
     */
    @Transactional
    public void deleteFileDetails(int fileDetailsId, int principalId) {
        int fileInfoId = fileDetailsRepository.findFileInfoIdOf(fileDetailsId)
                .orElseThrow(() -> new ResourceNotFoundException("fileDetails with id=" + fileDetailsId + " not exists"));
        deleteRevision(fileInfoId, fileDetailsId, principalId);
    }

    private void deleteRevision(int fileInfoId, int fileDetailsId, int principalId) {
        FileInfo fileInfo = lockFile(fileInfoId);
        // Removing a version is a write into the file's folder, judged like a new version is: on
        // the file's own folder_id, failing closed. The v1 delete used to skip this - with folder
        // access on, the endpoint permission alone let a caller remove any file in the system.
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), fileInfo);
        fileLockService.requireNotLockedByOther(fileInfo, principalId);
        // Found in the file as it is now that it is locked: a revision deleted meanwhile is not one of its own.
        FileDetails fileDetails = fileInfo.getFileDetailsList().stream()
                .filter(revision -> revision.getId() == fileDetailsId)
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException(
                        "fileDetails with id=" + fileDetailsId + " and fileInfoId=" + fileInfoId + " not exists"));

        if (fileInfo.getFileDetailsList().size() == 1) {
            // The last revision takes the file with it, as it always did.
            trash.binFile(fileInfo, principalId);
            return;
        }
        trash.binRevision(fileInfo, fileDetails, principalId);
    }

    // ------------------------------------------------------------------ queries

    /** The bytes of a publicly visible version — reachable without signing in. */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public FileDownloadDTO downloadPublicFile(int fileDetailsId) {
        return open(() -> fileDetailsRepository.findPublicFile(fileDetailsId).orElseThrow(
                () -> new ResourceNotFoundException("public fileDetails with id=" + fileDetailsId + " not exists")
        ));
    }

    /**
     * The bytes of a revision a share link names - <b>no access check</b>, because the link is the
     * access: {@link ShareLinkService} has verified the token, the expiry, the count and the
     * password before asking, and nothing else may call this. A revision that is gone is a 404.
     */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public FileDownloadDTO downloadViaShareLink(int fileDetailsId) {
        return open(() -> behindShareLink(fileDetailsId));
    }

    private FileDetails behindShareLink(int fileDetailsId) {
        FileDetails fileDetails = fileDetailsRepository.findByIdWithFileInfo(fileDetailsId).orElseThrow(
                () -> new ResourceNotFoundException("fileDetails with id=" + fileDetailsId + " not exists")
        );
        // ShareLinkService answers nothing for a link to a file in the recycle bin; said here too (roadmap 13.1).
        FolderAccessService.requireOutsideBin(fileDetails.getFileInfo());
        return fileDetails;
    }

    /**
     * The bytes of any version.
     *
     * <p>Two checks, and they are different questions. The {@code DOWNLOAD_FILE} permission on the
     * endpoint says this principal may download <em>something</em>; the folder check here says they
     * may download <em>this</em>. Until the second existed, holding the permission was enough to
     * enumerate ids and pull every file in the system, private ones included
     * ({@code docs/issues.md}, issue 14).
     */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public FileDownloadDTO downloadFile(int fileDetailsId, int principalId) {
        return open(() -> revisionToDownload(fileDetailsId, principalId));
    }

    private FileDetails revisionToDownload(int fileDetailsId, int principalId) {
        FileDetails fileDetails = fileDetailsRepository.findByIdWithFileInfo(fileDetailsId).orElseThrow(
                () -> new ResourceNotFoundException("fileDetails with id=" + fileDetailsId + " not exists")
        );

        folderAccessService.requireOpenAccess(folderAccessService.accessFor(principalId), fileDetails.getFileInfo(), principalId);

        return fileDetails;
    }

    /**
     * The bytes of a file named by the file's own id rather than a revision's - what a client that
     * keeps only the file's id downloads with (the v1 {@code file-info/{id}/download}).
     *
     * <p>The revision is chosen in two steps. The version: the file's latest ({@code lastVersion})
     * unless {@code version} names another. The format: the only one that version has, unless
     * {@code format} picks one by extension (without case, with or without the dot). A version with
     * several formats and no {@code format} is a 400 that lists them - picking one silently would
     * hand a client a PDF one day and a DOCX the next.
     *
     * <p>Judged like every download, on the file's own folder, before anything about its versions
     * is said: a caller who may not read the file learns nothing about which versions exist.
     *
     * @throws ResourceNotFoundException no such file, version or format
     * @throws InvalidDataException      a version below 1, or several formats and none chosen
     */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public FileDownloadDTO downloadFileRevision(int fileInfoId, Integer version, String format, int principalId) {
        return open(() -> revisionToDownload(fileInfoId, version, format, principalId));
    }

    private FileDetails revisionToDownload(int fileInfoId, Integer version, String format, int principalId) {
        FileInfo fileInfo = getFileInfoWithFileDetails(fileInfoId);
        folderAccessService.requireOpenAccess(folderAccessService.accessFor(principalId), fileInfo, principalId);

        if (version != null && version < 1) {
            throw new InvalidDataException("version must be 1 or more, got " + version);
        }
        int wanted = version == null ? fileInfo.getLastVersion() : version;
        List<FileDetails> atVersion = fileInfo.getFileDetailsList().stream()
                .filter(details -> details.getVersion() == wanted)
                .sorted(java.util.Comparator.comparing(FileDetails::getFileExtension, String.CASE_INSENSITIVE_ORDER))
                .toList();
        if (atVersion.isEmpty()) {
            throw new ResourceNotFoundException("file id=" + fileInfoId + " has no version " + wanted
                    + "; its latest is " + fileInfo.getLastVersion());
        }

        String extension = format == null ? "" : format.trim().replaceFirst("^\\.", "");
        List<FileDetails> chosen = extension.isEmpty() ? atVersion : atVersion.stream()
                .filter(details -> details.getFileExtension().equalsIgnoreCase(extension))
                .toList();
        String formats = String.join(", ", atVersion.stream().map(FileDetails::getFileExtension).toList());
        if (chosen.isEmpty()) {
            throw new ResourceNotFoundException("version " + wanted + " of file id=" + fileInfoId
                    + " has no format " + extension + "; it has: " + formats);
        }
        if (chosen.size() > 1) {
            throw new InvalidDataException("version " + wanted + " of file id=" + fileInfoId
                    + " has several formats (" + formats + "); name one with ?format=");
        }
        return chosen.getFirst();
    }

    /**
     * The file list, restricted to what this person's folder grants reach.
     *
     * <p>The restriction goes into the query, never onto the fetched page: the page and its total
     * both come from the database, so filtering afterwards would leave the pager counting rows the
     * caller cannot see.
     */
    public PageResponse<FileInfoDTO> getPageFileInfo(int pageSize, int pageNumber, String search, int principalId) {
        return getPageFileInfo(pageSize, pageNumber, search, FileOrder.NEWEST, principalId);
    }

    /** {@link #getPageFileInfo(int, int, String, int)}, in the order the reader chose. */
    public PageResponse<FileInfoDTO> getPageFileInfo(int pageSize, int pageNumber, String search, FileOrder order, int principalId) {

        Pageable pageable = PageRequest.of(pageNumber, pageSize, order.sort());
        // What this person may read, applied inside the query against each file's own folder
        // (roadmap 7.2 step 3), as a condition on their grants - never as the readable folders'
        // ids, which a large grant made a statement PostgreSQL refuses (roadmap 12.4).
        FolderReadScope scope = folderAccessService.readScope(principalId);

        // An empty key - no search, or one of only spaces and marks - lists everything, through a
        // query that does not search at all (issue 21).
        String key = SearchKey.forSearch(search);
        Page<FileInfo> page;
        if (scope.unrestricted()) {
            page = key.isEmpty()
                    ? fileInfoRepository.findPageWithFolder(pageable)
                    : fileInfoRepository.search(SearchTerms.escapeLike(key), pageable);
        } else if (scope.nothing()) {
            // Granted nothing: an empty page, without asking the database.
            page = Page.empty(pageable);
        } else if (scope.files()) {
            // Some files were given to this person one by one (roadmap 13.25): those as well.
            page = key.isEmpty()
                    ? fileInfoRepository.findPageReadableOrOpened(scope.userId(), scope.apiKeyId(), pageable)
                    : fileInfoRepository.searchReadableOrOpened(SearchTerms.escapeLike(key), scope.userId(), scope.apiKeyId(), pageable);
        } else {
            page = key.isEmpty()
                    ? fileInfoRepository.findPageReadable(scope.userId(), scope.apiKeyId(), pageable)
                    : fileInfoRepository.searchReadable(SearchTerms.escapeLike(key), scope.userId(), scope.apiKeyId(), pageable);
        }

        // The ancestors of every folder on the page in one query, so the conversion below adds no
        // query per row - which is why the rows are converted as a list rather than one by one.
        Map<Integer, List<Folder>> ancestry = folderService.ancestryOf(
                page.getContent().stream().map(FileInfo::getFolder).toList());
        Set<Integer> obsolete = obsoleteRevisions.amongFiles(page.getContent().stream().map(FileInfo::getId).toList());
        return PageResponse.of(page, page.getContent().stream()
                .map(f -> {
                    FileInfoDTO dto = FileMapper.toListDto(f, ancestry.get(f.getFolder().getId()));
                    dto.setObsolete(obsolete.contains(f.getId()));
                    return dto;
                })
                .toList());
    }

    public PageResponse<PublicFileDetailsDTO> getPagePublicFiles(int pageSize, int pageNumber, String search) {

        Pageable pageable = PageRequest.of(pageNumber, pageSize, NEWEST_FIRST);
        String key = SearchKey.forSearch(search);
        Page<FileDetails> page = key.isEmpty()
                ? fileDetailsRepository.findPublicFiles(pageable)
                : fileDetailsRepository.searchPublicFiles(SearchTerms.escapeLike(key), pageable);

        Map<Integer, List<Folder>> ancestry = folderService.ancestryOf(
                page.getContent().stream().map(d -> d.getFileInfo().getFolder()).toList());
        Set<Integer> obsolete = obsoleteRevisions.amongRevisions(page.getContent().stream().map(FileDetails::getId).toList());
        return PageResponse.of(page, page.getContent().stream()
                .map(d -> {
                    PublicFileDetailsDTO dto = FileMapper.toPublicDto(d, ancestry.get(d.getFileInfo().getFolder().getId()));
                    dto.setObsolete(obsolete.contains(d.getId()));
                    return dto;
                })
                .toList());
    }

    /**
     * Whether a file of this name already exists in this folder - the names compared by their
     * folded key ({@link SearchKey}), so that one written with the half-space and one without, or
     * with Persian digits and with ASCII ones, are the same name on either database (issue 86).
     */
    public boolean isDuplicate(String fileName, int folderId) {
        return fileInfoRepository.existsByFolderIdAndSearchName(folderId, SearchKey.of(fileName, SearchKey.NAME_LENGTH));
    }

    /**
     * The number of the file with this external id - the only way the v1 API names a file since
     * 2.4.0. An external id no file has is a 404, as an unknown number was.
     */
    public int fileInfoIdOf(ExternalId externalId) {
        return fileInfoRepository.findIdByExternalId(externalId.value()).orElseThrow(
                () -> new ResourceNotFoundException("file info not exists, externalId=" + externalId));
    }

    /** The external id of the file with this number, while there is one. */
    @Transactional(readOnly = true)
    public Optional<String> externalIdOf(int fileInfoId) {
        return fileInfoRepository.findById(fileInfoId).map(FileInfo::getExternalId);
    }

    /** The number of the revision with this external id; see {@link #fileInfoIdOf}. */
    public int fileDetailsIdOf(ExternalId externalId) {
        return fileDetailsRepository.findIdByExternalId(externalId.value()).orElseThrow(
                () -> new ResourceNotFoundException("fileDetails not exists, externalId=" + externalId));
    }

    /** A new external id: a random (version 4) UUID, lower case, as every stored one is. */
    static String newExternalId() {
        return UUID.randomUUID().toString();
    }

    /** Revisions shown per page on the file page (issue 127). */
    public static final int REVISIONS_PAGE_SIZE = 20;

    /**
     * One file with a page of its revisions, newest first, the current revision, and its check-out lock state.
     *
     * @param openedOnly the reader may not read the file's folder: this file was given to them by itself (roadmap 13.25),
     *                   and the page shows them what there is to read and nothing to do
     * @param writable   the reader may write in the file's folder
     */
    public record FileRevisionsPage(FileInfoDTO file, FileDetailsDTO currentRevision,
                                    PageResponse<FileDetailsDTO> revisions, FileLockDTO lock,
                                    S3Address.Location s3Location, boolean openedOnly, boolean writable) {
    }

    /**
     * One file with its revisions paged, newest 20 per page, the current revision always supplied
     * (issue 127) - refused when it is outside the caller's folders.
     */
    public FileRevisionsPage getFileInfoPage(int id, int revisionPage, int principalId) {
        FileInfo fileInfo = fileInfoRepository.findByIdWithFolderAndCreator(id).orElseThrow(
                () -> new ResourceNotFoundException("file info not exists, id=" + id));
        FolderAccess access = folderAccessService.accessFor(principalId);
        folderAccessService.requireOpenAccess(access, fileInfo, principalId);

        int pageNumber = PageRequests.number(revisionPage);
        Page<FileDetails> page = fileDetailsRepository.findPageByFileInfoId(id,
                PageRequest.of(pageNumber, REVISIONS_PAGE_SIZE));
        if (pageNumber > 0 && page.getTotalPages() > 0 && pageNumber >= page.getTotalPages()) {
            pageNumber = page.getTotalPages() - 1;
            page = fileDetailsRepository.findPageByFileInfoId(id, PageRequest.of(pageNumber, REVISIONS_PAGE_SIZE));
        }

        List<FileDetailsDTO> items = page.getContent().stream().map(FileMapper::toDtoWithApiKey).toList();
        FileDetailsDTO currentRevision;
        if (pageNumber == 0) {
            currentRevision = items.isEmpty() ? null : items.getFirst();
        } else {
            Page<FileDetails> newest = fileDetailsRepository.findPageByFileInfoId(id, PageRequest.of(0, 1));
            currentRevision = newest.getContent().isEmpty() ? null
                    : FileMapper.toDtoWithApiKey(newest.getContent().getFirst());
        }

        List<Folder> ancestry = folderService.ancestryOf(fileInfo.getFolder());
        FileInfoDTO dto = FileMapper.toFileOnlyDto(fileInfo, ancestry);
        dto.setFileDetailsDTOS(items);
        markObsolete(dto, items, currentRevision);
        PageResponse<FileDetailsDTO> revisions = PageResponse.of(page, items);
        return new FileRevisionsPage(dto, currentRevision, revisions, fileLockService.viewOf(fileInfo, principalId),
                S3Address.ofAncestry(ancestry), !folderAccessService.allowsRead(access, fileInfo),
                access.canWrite(fileInfo.getFolder().getPath()));
    }

    /** Says on the page's revisions, and on the file by its latest one, which are no longer in force (issue 134). */
    private void markObsolete(FileInfoDTO file, List<FileDetailsDTO> page, FileDetailsDTO latest) {
        List<FileDetailsDTO> shown = new ArrayList<>(page);
        if (latest != null) {
            shown.add(latest);
        }
        Set<Integer> obsolete = obsoleteRevisions.amongRevisions(shown.stream().map(FileDetailsDTO::getId).distinct().toList());
        shown.forEach(revision -> revision.setObsolete(obsolete.contains(revision.getId())));
        file.setObsolete(latest != null && latest.isObsolete());
    }

    /** One file with its versions, for the file page — refused when it is outside the caller's folders. */
    public FileInfoDTO getFileInfoDtoWithFileDetails(int id, int principalId) {
        FileInfo fileInfo = getFileInfoWithFileDetails(id);

        folderAccessService.requireOpenAccess(folderAccessService.accessFor(principalId), fileInfo, principalId);

        return FileMapper.withApiKeyTitles(
                FileMapper.toDto(fileInfo, folderService.ancestryOf(fileInfo.getFolder())), fileInfo);
    }

    FileInfo getFileInfoWithFileDetails(int id) {
        return fileInfoRepository.findByIdAndFetchFileDetails(id).orElseThrow(
                () -> new ResourceNotFoundException("file info not exists, id=" + id)
        );
    }

    // ------------------------------------------------------------------ internals

    private FileInfo getFileInfo(int id) {
        return fileInfoRepository.findById(id).orElseThrow(
                () -> new ResourceNotFoundException("file info with id=" + id + " not exists")
        );
    }

    /**
     * The revision found, and may be read - in a transaction of its own that is over before the store is asked for the
     * bytes: an object store that does not answer then holds up the downloads, and not every connection of the pool with
     * them (issue 170). A caller with a transaction open keeps its connection as it did.
     */
    private FileDownloadDTO open(Supplier<FileDetails> find) {
        AtomicReference<String> storageKey = new AtomicReference<>();
        FileDownloadDTO download = rows.execute(status -> {
            FileDetails fileDetails = find.get();
            // The stored key, not a path rebuilt from the taxonomy: where the bytes are is what was
            // recorded when they were written (roadmap 7.1).
            storageKey.set(fileDetails.getStorageKey());
            return toDownload(fileDetails);
        });
        download.setResource(blobStore.open(StorageKey.of(storageKey.get())));
        return download;
    }

    /** What a download says of its revision - all but its bytes. */
    private static FileDownloadDTO toDownload(FileDetails fileDetails) {

        FileDownloadDTO fileDownloadDTO = new FileDownloadDTO();
        // Served as what the extension says, not as what the row says (issue 13): rows from
        // before V2.5 hold whatever the client declared, and a row this cannot place is a plain
        // binary the browser is told to save.
        fileDownloadDTO.setContentType(ContentTypes.servedTypeFor(fileDetails.getFileExtension())
                .orElse(MediaType.APPLICATION_OCTET_STREAM_VALUE));
        fileDownloadDTO.setInlineSafe(ContentTypes.inlineSafe(fileDetails.getFileExtension()));
        fileDownloadDTO.setFileName(fileDetails.getFileName());
        fileDownloadDTO.setFileDetailsId(fileDetails.getId());
        fileDownloadDTO.setFileDetailsExternalId(fileDetails.getExternalId());
        // Every caller of this loaded the revision with its file (findByIdWithFileInfo,
        // findPublicFile, or the file with its revisions), so this reads no row.
        fileDownloadDTO.setFileExternalId(fileDetails.getFileInfo().getExternalId());
        fileDownloadDTO.setVersion(fileDetails.getVersion());
        fileDownloadDTO.setChecksumSha256(fileDetails.getChecksumSha256());
        // The parent is loaded (above); its folder is read by id, which a lazy reference answers
        // without loading the folder.
        fileDownloadDTO.setFileInfoId(fileDetails.getFileInfo().getId());
        fileDownloadDTO.setFolderId(fileDetails.getFileInfo().getFolder() == null
                ? null : fileDetails.getFileInfo().getFolder().getId());
        return fileDownloadDTO;
    }

    /**
     * Writes the bytes of one revision, through {@link StorageWriter} so that they cannot survive
     * a transaction that does not commit (roadmap 2.3, issue 3), and records on the row what the
     * store computed while writing them ({@link StoredBlob}): the SHA-256 (issue 7), and the size -
     * the bytes that reached the store, which is what the column has to describe. The row is
     * managed, so both reach the database with the commit that keeps the bytes.
     *
     * @param folder the file's folder. Held and asked again once the bytes are written, not before: a delete of the folder
     *               does not wait for a large upload, and an upload that finds it gone is refused and its bytes removed
     *               (issue 167). Before the queue's lock, which a delete of the folder takes after the folder's. The
     *               quotas above it are asked again after it, with what else was uploaded meanwhile (issue 166).
     */
    private void store(FileDetails fileDetails, MultipartFile file, Folder folder,
                       boolean checkFolderAccess, boolean isNewFile, int principalId) {
        String pathBefore = folder.getPath();
        String classPathBefore = folder.getClassPath();
        String storageKey = fileDetails.getStorageKey();
        StoredBlob stored;
        try {
            stored = storageWriter.write(storageKey, file.getInputStream());
        } catch (IOException e) {
            logger.error("could not read the uploaded file for key=" + storageKey, e);
            throw new BusinessException("error in saving file, check logs");
        }
        if (stored.sizeBytes() != fileDetails.getFileSize()) {
            logger.warn("fileDetails id={}: {} bytes declared, {} stored; the row records what was stored",
                    fileDetails.getId(), fileDetails.getFileSize(), stored.sizeBytes());
            fileDetails.setFileSize(stored.sizeBytes());
        }
        fileDetails.setChecksumSha256(stored.checksumSha256());
        holdLiveFolder(folder.getId());
        // Refresh after acquiring FOR SHARE so any concurrent move or folder-class change that
        // committed while bytes were streaming is visible before checking access, container status,
        // mirrored tags, and quotas (issue 191).
        entityManager.refresh(folder);
        if (folder.getFolderClass() != null && entityManager.contains(folder.getFolderClass())) {
            entityManager.refresh(folder.getFolderClass());
        }
        if (!Objects.equals(pathBefore, folder.getPath()) || !Objects.equals(classPathBefore, folder.getClassPath())) {
            if (isNewFile) {
                requireHoldsFiles(folder);
            }
            if (checkFolderAccess) {
                folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), folder);
            }
            if (isNewFile) {
                tagMirrorService.retag(fileDetails.getFileInfo());
            }
        }
        folderQuotaService.requireStillRoom(folder, stored.sizeBytes());
        // Every new revision - the form, v1, v2 and S3 alike, every one of them stored here - is queued
        // for its contents to be read (roadmap 11.2), in this transaction: rolled back, it is not queued.
        contentQueue.enqueue(fileDetails.getId());
        fileMetrics.uploaded(stored.sizeBytes());
    }

    private static void requireValidState(int newState) {
        if (newState != STATE_ACTIVE && newState != STATE_DISABLED) {
            throw new InvalidDataException("newState not correct");
        }
    }

    private static String getFileExtension(String fileName) {
        return fileName.substring(fileName.lastIndexOf(".") + 1);
    }
}

package com.hnp.filemanagement.webdav;

import java.util.Objects;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.file.domain.DownloadChannel;
import com.hnp.filemanagement.file.domain.UploadPolicyService;
import com.hnp.filemanagement.folder.domain.FolderLevelService;
import com.hnp.filemanagement.shared.validation.ValidationUtil;
import org.springframework.security.access.prepost.PreAuthorize;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileDownloadDTO;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileLockDTO;
import com.hnp.filemanagement.file.domain.FileLockProperties;
import com.hnp.filemanagement.file.domain.FileLockService;
import com.hnp.filemanagement.file.domain.FileLockedException;
import com.hnp.filemanagement.file.domain.FileNames;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.file.web.DownloadAudit;
import com.hnp.filemanagement.file.web.SpooledRequestBody;
import com.hnp.filemanagement.file.web.UploadSpace;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.FolderTreeDeleteService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.core.io.InputStreamSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Core WebDAV (RFC 4918) operations mapped onto the DMS folder tree, revisions, recycle bin,
 * folder/class access, file check-out locks (13.4), and per-user Office scratch area (roadmap 13.19).
 *
 * <p>No file is held in memory, and no connection while a client sends one: a {@code PUT} is
 * {@link #checkPut}, then {@link #receive} outside any transaction, then {@link #put} from the disk.
 */
@Service
@Transactional(readOnly = true)
public class WebDavService {

    public static final String MOUNT = "/dav";
    private static final int MAX_LOCK_SECONDS = 86_400;
    private static final String TRUNCATED_NOTE_NAME = "_MORE_ITEMS_TRUNCATED.txt";

    public record DownloadResult(
            InputStreamSource body,
            String fileName,
            String contentType,
            long contentLength,
            String etag,
            Instant lastModified
    ) {}

    public record PutResult(int statusCode, String etag) {}

    public record LockResult(WebDavXml.ActiveLock lock) {}

    private final FolderLevelService folderLevels;
    private final UploadPolicyService uploadPolicy;
    private final FolderRepository folderRepository;
    private final FolderService folderService;
    private final FolderTreeDeleteService folderTreeDeleteService;
    private final FolderAccessService folderAccessService;
    private final FileInfoRepository fileInfoRepository;
    private final FileDetailsRepository fileDetailsRepository;
    private final FileService fileService;
    private final FileLockService fileLockService;
    private final DownloadAudit downloadAudit;
    private final WebDavScratchStore scratchStore;
    private final WebDavProperties properties;
    private final FileLockProperties lockProperties;
    private final UploadSpace uploadSpace;
    private final UserRepository userRepository;
    private final Clock clock;

    public WebDavService(FolderRepository folderRepository,
                         FolderLevelService folderLevels,
                         UploadPolicyService uploadPolicy,
                         FolderService folderService,
                         FolderTreeDeleteService folderTreeDeleteService,
                         FolderAccessService folderAccessService,
                         FileInfoRepository fileInfoRepository,
                         FileDetailsRepository fileDetailsRepository,
                         FileService fileService,
                         FileLockService fileLockService,
                         DownloadAudit downloadAudit,
                         WebDavScratchStore scratchStore,
                         WebDavProperties properties,
                         FileLockProperties lockProperties,
                         UploadSpace uploadSpace, UserRepository userRepository,
                         Clock clock) {
        this.folderLevels = folderLevels;
        this.uploadPolicy = uploadPolicy;
        this.folderRepository = folderRepository;
        this.folderService = folderService;
        this.folderTreeDeleteService = folderTreeDeleteService;
        this.folderAccessService = folderAccessService;
        this.fileInfoRepository = fileInfoRepository;
        this.fileDetailsRepository = fileDetailsRepository;
        this.fileService = fileService;
        this.fileLockService = fileLockService;
        this.downloadAudit = downloadAudit;
        this.scratchStore = scratchStore;
        this.properties = properties;
        this.lockProperties = lockProperties;
        this.uploadSpace = uploadSpace;
        this.userRepository = userRepository;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ PROPFIND

    @PreAuthorize(FolderAccessService.BROWSE)
    public List<WebDavXml.ResourceProp> propfind(List<String> segments, int depth, UserDetailsImpl user) {
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        Folder root = folderService.root();

        if (segments.isEmpty()) {
            List<WebDavXml.ResourceProp> out = new ArrayList<>();
            out.add(collectionProp(WebDavXml.encodeHref(MOUNT, List.of(), true), "Home", root.getCreatedAt(), root.getUpdatedAt()));
            if (depth >= 1) {
                if (addVisibleChildFolders(out, root, List.of(), access, properties.maxListing()) <= 0) {
                    out.add(truncatedNote(segments));
                }
            }
            return out;
        }

        ResolvedTarget target = resolveTarget(segments, user, access);
        if (target == null) {
            throw new ResourceNotFoundException("webdav resource not found: /" + String.join("/", segments));
        }

        List<WebDavXml.ResourceProp> out = new ArrayList<>();
        if (target.isFolder()) {
            Folder folder = target.folder();
            String href = WebDavXml.encodeHref(MOUNT, segments, true);
            out.add(collectionProp(href, folder.getName(), folder.getCreatedAt(), folder.getUpdatedAt()));
            if (depth >= 1) {
                int remaining = properties.maxListing();
                remaining = addVisibleChildFolders(out, folder, segments, access, remaining);
                if (remaining > 0) {
                    remaining = addVisibleFolderFiles(out, folder, segments, access, principalId, remaining);
                }
                // Show caller's own active scratch/temp files in this folder (never visible to others).
                for (WebDavScratchStore.ScratchEntry se : visibleScratch(user, access, folder)) {
                    if (remaining <= 0) {
                        break;
                    }
                    List<String> childSegs = appendSegment(segments, se.name());
                    String childHref = WebDavXml.encodeHref(MOUNT, childSegs, false);
                    WebDavXml.ActiveLock lock = se.lockToken() == null ? null
                            : new WebDavXml.ActiveLock(se.lockToken(), user.getUsername(), properties.defaultLockSeconds(), childHref);
                    out.add(new WebDavXml.ResourceProp(childHref, se.name(), false, se.size(),
                            "application/octet-stream", "scratch-" + se.lastModified().toEpochMilli(),
                            se.lastModified(), se.lastModified(), lock));
                    remaining--;
                }
                if (remaining <= 0) {
                    out.add(truncatedNote(segments));
                }
            }
            return out;
        }

        if (target.isScratch()) {
            WebDavScratchStore.ScratchEntry se = target.scratch();
            String href = WebDavXml.encodeHref(MOUNT, segments, false);
            WebDavXml.ActiveLock lock = se.lockToken() == null ? null
                    : new WebDavXml.ActiveLock(se.lockToken(), user.getUsername(), properties.defaultLockSeconds(), href);
            out.add(new WebDavXml.ResourceProp(href, se.name(), false, se.size(),
                    "application/octet-stream", "scratch-" + se.lastModified().toEpochMilli(),
                    se.lastModified(), se.lastModified(), lock));
            return out;
        }

        // DMS file revision
        out.add(fileProp(segments, target.fileInfo(), target.revision(), principalId));
        return out;
    }

    // ------------------------------------------------------------------ GET / HEAD

    public DownloadResult getOrHead(List<String> segments, boolean recordDownload, UserDetailsImpl user) {
        requireAuthority(user, PermissionEnum.DOWNLOAD_FILE);
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        ResolvedTarget target = resolveTarget(segments, user, access);
        if (target == null || target.isFolder()) {
            throw new ResourceNotFoundException("webdav file not found");
        }
        if (target.isScratch()) {
            WebDavScratchStore.ScratchEntry entry = target.scratch();
            return new DownloadResult(scratchStore.source(principalId, target.parentFolder().getId(), entry.name()),
                    entry.name(), "application/octet-stream", entry.size(),
                    "scratch-" + entry.lastModified().toEpochMilli(), entry.lastModified());
        }
        FileDetails rev = target.revision();
        FileDownloadDTO download = fileService.downloadFile(rev.getId(), principalId);
        if (recordDownload) {
            downloadAudit.served(download, DownloadChannel.DAV);
        }
        String etag = etagOf(rev);
        Instant modified = rev.getUpdatedAt() != null ? rev.getUpdatedAt() : rev.getCreatedAt();
        return new DownloadResult(download.getResource(), rev.getFileName(), download.getContentType(),
                rev.getFileSize(), etag, modified);
    }

    // ------------------------------------------------------------------ PUT (new file, new version, scratch)

    /** Refuses a {@code PUT} that cannot succeed before a byte of it is read. */
    public void checkPut(List<String> segments, long contentLength, UserDetailsImpl user) {
        putTarget(segments, contentLength, user);
    }

    /**
     * Writes the client's body to a temporary file, with no transaction and so no connection held: a
     * slow client would otherwise keep one of the pool's for as long as it takes to send the file.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public SpooledRequestBody receive(List<String> segments, InputStream body, long contentLength,
                                      String contentType) throws IOException {
        return SpooledRequestBody.spool(segments.getLast(), contentType, body, contentLength,
                uploadPolicy.largestBodyBytes(), uploadSpace);
    }

    /** Stores a body already received; everything {@link #checkPut} asked is asked again, now with its real size. */
    @Transactional(rollbackFor = Exception.class)
    public PutResult put(List<String> segments, MultipartFile body, UserDetailsImpl user) throws IOException {
        int principalId = user.getId();
        // The name held before the file is looked at: two saves of one file are two versions of it, one after the other,
        // and the first save of a new one is a file and then a version (issue 163).
        holdName(resolveParentFolder(segments, folderAccessService.accessFor(principalId)), segments.getLast());
        Folder parent = putTarget(segments, body.getSize(), user);
        String fileName = segments.getLast();

        // Office temp/lock files live strictly in the user's private scratch area.
        if (WebDavScratchStore.isScratchName(fileName)) {
            boolean existed = scratchStore.find(principalId, parent.getId(), fileName).isPresent();
            WebDavScratchStore.ScratchEntry saved =
                    scratchStore.put(principalId, parent.getId(), fileName, body, body.getSize());
            return new PutResult(existed ? 204 : 201, "scratch-" + saved.lastModified().toEpochMilli());
        }

        // Windows Explorer drag-and-drop sends an initial 0-byte PUT before streaming the real file.
        // Stage 0-byte placeholders in the user's scratch store so magic-byte detection never fails on 0 bytes.
        if (body.isEmpty() && findFileByExactFileName(parent.getId(), fileName).isEmpty()) {
            requireAuthority(user, PermissionEnum.SAVE_NEW_FILE);
            WebDavScratchStore.ScratchEntry staged = scratchStore.put(principalId, parent.getId(), fileName, body, 0);
            return new PutResult(201, "scratch-" + staged.lastModified().toEpochMilli());
        }

        PutResult result = storeIntoDms(parent, fileName, body, user);
        afterCommit(() -> scratchStore.delete(principalId, parent.getId(), fileName));
        return result;
    }

    private Folder putTarget(List<String> segments, long size, UserDetailsImpl user) {
        if (segments.isEmpty()) {
            throw new InvalidDataException("cannot PUT to root collection");
        }
        FolderAccess access = folderAccessService.accessFor(user.getId());
        Folder parent = resolveParentFolder(segments, access);
        folderAccessService.requireWriteAccess(access, parent);
        requireUploadTarget(parent, segments.getLast(), size, user);
        return parent;
    }

    // ------------------------------------------------------------------ MKCOL

    @Transactional
    public void mkcol(List<String> segments, UserDetailsImpl user) {
        requireAuthority(user, PermissionEnum.REST_CREATE_FOLDER);
        if (segments.isEmpty()) {
            throw new AlreadyMappedException();
        }
        FolderAccess access = folderAccessService.accessFor(user.getId());
        Folder parent = resolveParentFolder(segments, access);
        String name = segments.get(segments.size() - 1);
        folderAccessService.requireWriteAccess(access, parent);
        if (findFileByExactFileName(parent.getId(), name).isPresent()
                || folderRepository.findByParentIdAndNameIgnoreCase(parent.getId(), name).isPresent()) {
            throw new AlreadyMappedException();
        }
        String newTagGroup = parent.getKind() == FolderKind.ROOT ? name : null;
        folderService.create(parent.getId(), name, name, null, newTagGroup, user.getId());
    }

    // ------------------------------------------------------------------ DELETE (to Recycle Bin!)

    @Transactional
    public void delete(List<String> segments, UserDetailsImpl user) {
        if (segments.isEmpty()) {
            throw new AccessDeniedException("cannot delete WebDAV root");
        }
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        ResolvedTarget target = resolveTarget(segments, user, access);
        if (target == null) {
            throw new ResourceNotFoundException("resource not found");
        }
        if (target.isScratch()) {
            folderAccessService.requireWriteAccess(access, target.parentFolder());
            scratchStore.delete(principalId, target.parentFolder().getId(), target.scratch().name());
            return;
        }
        if (target.isFolder()) {
            Folder folder = target.folder();
            if (FolderService.isSystemFolder(folder)) {
                throw new AccessDeniedException("system folders cannot be deleted");
            }
            folderAccessService.requireWriteAccess(access, target.parentFolder());
            boolean hasChildren = folderRepository.existsByParentId(folder.getId())
                    || fileInfoRepository.existsByFolderId(folder.getId());
            if (hasChildren) {
                requireAuthority(user, PermissionEnum.REST_DELETE_FOLDER_TREE);
                folderTreeDeleteService.deleteTree(folder.getId(), principalId);
            } else {
                requireAuthority(user, PermissionEnum.REST_DELETE_FOLDER);
                folderTreeDeleteService.deleteEmpty(folder.getId(), principalId);
            }
            return;
        }
        requireAuthority(user, PermissionEnum.REST_DELETE_FILE_INFO);
        fileService.holdForChange(target.fileInfo().getId());
        requireSingleFormat(target);
        fileService.deleteCompleteFileById(target.fileInfo().getId(), principalId);
    }

    // ------------------------------------------------------------------ MOVE (includes Office Safe-Save!)

    @Transactional(rollbackFor = Exception.class)
    public int move(List<String> sourceSegments, List<String> destSegments,
                    boolean overwrite, UserDetailsImpl user) throws IOException {
        if (sourceSegments.isEmpty() || destSegments.isEmpty()) {
            throw new InvalidDataException("source and destination paths are required");
        }
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        ResolvedTarget source = resolveTarget(sourceSegments, user, access);
        if (source == null) {
            throw new ResourceNotFoundException("MOVE source not found");
        }
        if (source.isFolder() && FolderService.isSystemFolder(source.folder())) {
            throw new AccessDeniedException("system folders cannot be moved");
        }
        if (source.isScratch()) {
            folderAccessService.requireWriteAccess(access, source.parentFolder());
        } else if (!source.isFolder()) {
            folderAccessService.requireWriteAccess(access, source.fileInfo());
        }
        Folder destParent = resolveParentFolder(destSegments, access);
        String destName = destSegments.get(destSegments.size() - 1);
        if (!source.isFolder()) {
            folderAccessService.requireWriteAccess(access, destParent);
            if (WebDavScratchStore.isScratchName(destName)) {
                if (source.parentFolder().getId().equals(destParent.getId())
                        && sourceSegments.getLast().equalsIgnoreCase(destName)) {
                    throw new BusinessException("source and destination are identical");
                }
                // Office's backup of what is stored already is no upload: a file larger than the drive takes
                // today may still be opened, made smaller and saved.
                requireUploadTarget(destParent, destName, source.isScratch() ? source.scratch().size() : 0, user);
                if (!overwrite && scratchStore.find(principalId, destParent.getId(), destName).isPresent()) {
                    throw new PreconditionFailedException("destination exists");
                }
            }
        }

        // Case 1: Office backup step — DMS file moved to a scratch temp name (e.g., report.docx -> ~WRL0002.tmp).
        // Copy current revision bytes to user's private scratch instead of deleting/moving the real DMS file!
        if (!source.isFolder() && !source.isScratch() && WebDavScratchStore.isScratchName(destName)) {
            requireAuthority(user, PermissionEnum.DOWNLOAD_FILE);
            requireAuthority(user, PermissionEnum.SAVE_NEW_FILE_DETAILS);
            fileLockService.requireNotLockedByOther(source.fileInfo(), principalId);
            scratchStore.put(principalId, destParent.getId(), destName,
                    fileService.downloadFile(source.revision().getId(), principalId).getResource(),
                    source.revision().getFileSize());
            return 201;
        }

        // Case 2: Office commit step — Scratch temp file moved onto a real DMS file (e.g., ~WRL0001.tmp -> report.docx).
        // Commit bytes as ONE new DMS version (preserving file_info.id, external_id, history, and lock)!
        if (source.isScratch() && !WebDavScratchStore.isScratchName(destName)) {
            holdName(destParent, destName);
            requireUploadTarget(destParent, destName, source.scratch().size(), user);
            int sourceFolderId = source.parentFolder().getId();
            String sourceName = source.scratch().name();
            Optional<FileInfo> existing = findFileByExactFileName(destParent.getId(), destName);
            if (existing.isPresent() && !overwrite) {
                throw new PreconditionFailedException("destination already exists and Overwrite: F");
            }
            if (source.scratch().size() == 0 && existing.isEmpty()) {
                // An empty file renamed before anything was written to it ("New document" in Explorer):
                // still a placeholder, as an empty PUT is, until its bytes come.
                requireAuthority(user, PermissionEnum.SAVE_NEW_FILE);
                scratchStore.move(principalId, sourceFolderId, sourceName, destParent.getId(), destName);
                return 201;
            }
            PutResult res = storeIntoDms(destParent, destName, new StoredBody(destName, null, source.scratch().size(),
                    scratchStore.source(principalId, sourceFolderId, sourceName)), user);
            // Only once the revision is there for good: until then this is the only copy of the person's work.
            afterCommit(() -> scratchStore.delete(principalId, sourceFolderId, sourceName));
            return res.statusCode();
        }

        // Case 3: Scratch -> Scratch
        if (source.isScratch() && WebDavScratchStore.isScratchName(destName)) {
            scratchStore.move(principalId, source.parentFolder().getId(), source.scratch().name(),
                    destParent.getId(), destName);
            return 204;
        }

        // Case 4: DMS Folder -> DMS Folder (rename or move)
        if (source.isFolder()) {
            Folder srcFolder = source.folder();
            boolean sameParent = srcFolder.getParent() != null && srcFolder.getParent().getId().equals(destParent.getId());
            if (sameParent) {
                requireAuthority(user, PermissionEnum.REST_RENAME_FOLDER);
                folderService.rename(srcFolder.getId(), destName, destName, null, principalId);
            } else {
                requireAuthority(user, PermissionEnum.REST_MOVE_FOLDER);
                folderService.move(srcFolder.getId(), destParent.getId(), principalId);
                if (!srcFolder.getName().equals(destName)) {
                    requireAuthority(user, PermissionEnum.REST_RENAME_FOLDER);
                    folderService.rename(srcFolder.getId(), destName, destName, null, principalId);
                }
            }
            return 204;
        }

        // A web move retains the file identity, all revisions, formats, locks and history.
        // Never simulate a rename by copying one format and trashing the whole original.
        requireAuthority(user, PermissionEnum.REST_MOVE_FILE_INFO);
        fileService.holdForChange(source.fileInfo().getId());
        requireSingleFormat(source);
        if (!source.revision().getFileName().equalsIgnoreCase(destName)
                || source.parentFolder().getId().equals(destParent.getId())) {
            throw new BusinessException("file rename is not supported by the document store");
        }
        if (findFileByExactFileName(destParent.getId(), destName).isPresent() && !overwrite) {
            throw new PreconditionFailedException("destination exists");
        }
        fileService.moveFile(source.fileInfo().getId(), destParent.getId(), principalId);
        return 204;
    }

    // ------------------------------------------------------------------ COPY

    @Transactional(rollbackFor = Exception.class)
    public int copy(List<String> sourceSegments, List<String> destSegments,
                    boolean overwrite, UserDetailsImpl user) throws IOException {
        if (sourceSegments.isEmpty() || destSegments.isEmpty()) {
            throw new InvalidDataException("source and destination paths are required");
        }
        requireAuthority(user, PermissionEnum.DOWNLOAD_FILE);
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        ResolvedTarget source = resolveTarget(sourceSegments, user, access);
        if (source == null || source.isFolder()) {
            throw new ResourceNotFoundException("COPY source file not found");
        }
        Folder destParent = resolveParentFolder(destSegments, access);
        folderAccessService.requireWriteAccess(access, destParent);
        String destName = destSegments.get(destSegments.size() - 1);

        if (findFileByExactFileName(destParent.getId(), destName).isPresent() && !overwrite) {
            throw new PreconditionFailedException("destination already exists and Overwrite: F");
        }

        requireUploadTarget(destParent, destName,
                source.isScratch() ? source.scratch().size() : source.revision().getFileSize(), user);
        MultipartFile body;
        if (source.isScratch()) {
            body = new StoredBody(destName, null, source.scratch().size(),
                    scratchStore.source(principalId, source.parentFolder().getId(), source.scratch().name()));
        } else {
            FileDownloadDTO dl = fileService.downloadFile(source.revision().getId(), principalId);
            body = new StoredBody(destName, dl.getContentType(), source.revision().getFileSize(), dl.getResource());
        }
        if (WebDavScratchStore.isScratchName(destName)) {
            boolean existed = scratchStore.find(principalId, destParent.getId(), destName).isPresent();
            if (existed && !overwrite) {
                throw new PreconditionFailedException("destination already exists and Overwrite: F");
            }
            if (!isSamePlace(source, destParent, destName)) {
                scratchStore.put(principalId, destParent.getId(), destName, body, body.getSize());
            }
            return existed ? 204 : 201;
        }
        return storeIntoDms(destParent, destName, body, user).statusCode();
    }

    private static boolean isSamePlace(ResolvedTarget source, Folder destParent, String destName) {
        return source.isScratch() && source.parentFolder().getId().equals(destParent.getId())
                && source.scratch().name().equalsIgnoreCase(destName);
    }

    // ------------------------------------------------------------------ LOCK / UNLOCK (integrated with 13.4!)

    @Transactional
    public LockResult lock(List<String> segments, Integer timeoutSeconds, UserDetailsImpl user) {
        if (segments.isEmpty()) {
            throw new InvalidDataException("cannot lock root collection");
        }
        requireAuthority(user, PermissionEnum.CHECK_OUT_FILE);
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        String href = WebDavXml.encodeHref(MOUNT, segments, false);
        // A client may ask for less than it is given, never for more than the installation allows.
        int longest = Math.min(MAX_LOCK_SECONDS, lockProperties.maxHours() * 3600);
        int effectiveSeconds = Math.min(longest,
                timeoutSeconds != null && timeoutSeconds > 0 ? timeoutSeconds : properties.defaultLockSeconds());
        Duration duration = Duration.ofSeconds(effectiveSeconds);

        ResolvedTarget target = resolveTarget(segments, user, access);
        if (target == null) {
            // Office/Windows sometimes LOCKs a scratch or new file path before PUT.
            Folder parent = resolveParentFolder(segments, access);
            folderAccessService.requireWriteAccess(access, parent);
            String name = segments.get(segments.size() - 1);
            requireUploadTarget(parent, name, 0, user);
            String token = scratchStore.lock(principalId, parent.getId(), name, duration);
            return new LockResult(new WebDavXml.ActiveLock(token, user.getUsername(), effectiveSeconds, href));
        }
        if (target.isScratch()) {
            String token = scratchStore.lock(principalId, target.parentFolder().getId(), target.scratch().name(), duration);
            return new LockResult(new WebDavXml.ActiveLock(token, user.getUsername(), effectiveSeconds, href));
        }
        if (target.isFolder()) {
            throw new InvalidDataException("locking collections is not supported");
        }

        int hours = Math.max(1, (int) Math.ceil(effectiveSeconds / 3600.0));
        FileLockDTO lockDto = fileLockService.checkOut(target.fileInfo().getId(), hours, "WebDAV", principalId);
        long remainingSec = lockDto.expiresAt() == null ? effectiveSeconds
                : Math.max(60L, Duration.between(Instant.now(clock), lockDto.expiresAt()).getSeconds());
        return new LockResult(new WebDavXml.ActiveLock(lockDto.lockToken(), user.getUsername(), remainingSec, href));
    }

    @Transactional
    public void unlock(List<String> segments, String lockTokenHeader, UserDetailsImpl user) {
        if (segments.isEmpty()) {
            throw new InvalidDataException("cannot unlock root collection");
        }
        requireAuthority(user, PermissionEnum.CHECK_OUT_FILE);
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        ResolvedTarget target = resolveTarget(segments, user, access);
        if (target == null || target.isScratch()) {
            Folder parent = target == null ? resolveParentFolder(segments, access) : target.parentFolder();
            folderAccessService.requireWriteAccess(access, parent);
            if (!scratchStore.unlock(principalId, parent.getId(), segments.getLast(),
                    WebDavXml.extractLockToken(lockTokenHeader))) {
                throw new PreconditionFailedException("lock token mismatch");
            }
            return;
        }
        if (target.isFolder()) {
            return;
        }
        FileLockDTO status = fileLockService.statusOf(target.fileInfo().getId(), principalId);
        if (!status.locked()) {
            return;
        }
        if (!status.heldByCurrentUser()) {
            throw new FileLockedException(target.fileInfo().getId(), status.lockedByUsername(), status.expiresAt(),
                    "file is locked by another user", "file.lock.heldByOther", status.lockedByUsername());
        }
        String sentToken = WebDavXml.extractLockToken(lockTokenHeader);
        if (sentToken == null || !sentToken.equals(status.lockToken())) {
            throw new PreconditionFailedException("lock token mismatch");
        }
        fileLockService.checkIn(target.fileInfo().getId(), principalId);
    }

    // ------------------------------------------------------------------ internals

    /** Nothing to hold of a temporary file, which is its person's alone, or of a name no file can have. */
    private void holdName(Folder parent, String fileName) {
        if (!WebDavScratchStore.isScratchName(fileName) && !extensionOf(fileName).isEmpty()) {
            fileService.holdNamed(parent.getId(), FileNames.withoutExtension(fileName));
        }
    }

    // One DAV path selects a format. Whole-file operations would also affect its siblings.
    private static void requireSingleFormat(ResolvedTarget target) {
        String extension = target.revision().getFileExtension();
        if (target.fileInfo().getFileDetailsList().stream()
                .anyMatch(detail -> !extension.equalsIgnoreCase(detail.getFileExtension()))) {
            throw new BusinessException("manage multi-format documents in the web explorer");
        }
    }

    private boolean canUseScratch(UserDetailsImpl user, FolderAccess access, Folder folder) {
        return hasAnyAuthority(user, PermissionEnum.SAVE_NEW_FILE, PermissionEnum.SAVE_NEW_FILE_DETAILS)
                && folderAccessService.allowsWrite(access, folder);
    }

    private List<WebDavScratchStore.ScratchEntry> visibleScratch(UserDetailsImpl user, FolderAccess access, Folder folder) {
        if (!canUseScratch(user, access, folder)) return List.of();
        return scratchStore.listForFolder(user.getId(), folder.getId());
    }

    /** Validate Windows placeholders and temp files before creating anything on disk. */
    private void requireUploadTarget(Folder folder, String name, long size, UserDetailsImpl user) {
        if (!FolderService.acceptsFiles(folder)) {
            throw new AccessDeniedException("folder does not accept files");
        }
        if (size > uploadPolicy.largestBodyBytes()) throw new UploadTooLarge();
        if (folderRepository.findByParentIdAndNameIgnoreCase(folder.getId(), name).isPresent()) {
            throw new BusinessException("a folder already has this name");
        }
        if (WebDavScratchStore.isScratchName(name)) {
            requireAnyAuthority(user, PermissionEnum.SAVE_NEW_FILE, PermissionEnum.SAVE_NEW_FILE_DETAILS);
        } else {
            if (!ValidationUtil.checkCorrectFileName(name)) {
                throw new InvalidDataException("invalid file name");
            }
            var existing = fileInfoRepository.findByFolderIdAndFileNameWithDetails(folder.getId(), FileNames.withoutExtension(name));
            requireAuthority(user, existing.isPresent() ? PermissionEnum.SAVE_NEW_FILE_DETAILS : PermissionEnum.SAVE_NEW_FILE);
            uploadPolicy.requireAllowed(user.getId(), name, Math.max(0, size));
        }
    }

    static final class UploadTooLarge extends RuntimeException {}

    /** The folder a new resource would be made in is not there, or not there for this reader - RFC 4918's 409. */
    static final class MissingParentException extends RuntimeException {}

    /** {@code MKCOL} on a name that is taken - RFC 4918's 405. */
    static final class AlreadyMappedException extends RuntimeException {}

    private static void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    /** A property update is an Office compatibility acknowledgement, never a metadata write. */
    public void checkPropertyTarget(List<String> segments, UserDetailsImpl user) {
        FolderAccess access = folderAccessService.accessFor(user.getId());
        ResolvedTarget target = resolveTarget(segments, user, access);
        if (target == null) throw new ResourceNotFoundException("property target not found");
        if (target.isFolder()) {
            requireAuthority(user, PermissionEnum.REST_RENAME_FOLDER);
            if (FolderService.isSystemFolder(target.folder())) throw new AccessDeniedException("system folder");
            folderAccessService.requireWriteAccess(access, target.folder());
        } else {
            folderAccessService.requireWriteAccess(access, target.parentFolder());
            if (!target.isScratch()) {
                requireAnyAuthority(user, PermissionEnum.SAVE_NEW_FILE_DETAILS, PermissionEnum.REST_UPDATE_FILE_INFO_DESCRIPTION);
            }
        }
    }

    private PutResult storeIntoDms(Folder parent, String fileName, MultipartFile body, UserDetailsImpl user) {
        int principalId = user.getId();
        String baseName = FileNames.withoutExtension(fileName);
        String ext = extensionOf(fileName);

        Optional<FileInfo> existing = fileInfoRepository.findByFolderIdAndFileNameWithDetails(parent.getId(), baseName);
        if (existing.isPresent()) {
            requireAuthority(user, PermissionEnum.SAVE_NEW_FILE_DETAILS);
            FileInfo fileInfo = existing.get();
            List<FileDetails> revs = fileInfo.getFileDetailsList();
            FileDetails latest = revs.stream()
                    .max(Comparator.comparingInt(FileDetails::getVersion).thenComparingInt(FileDetails::getId))
                    .orElseThrow(() -> new BusinessException("existing file has no revisions"));

            boolean extExistsInLatest = revs.stream()
                    .filter(r -> r.getVersion().equals(fileInfo.getLastVersion()))
                    .anyMatch(r -> r.getFileExtension().equalsIgnoreCase(ext));

            FileUploadDTO upload = new FileUploadDTO();
            upload.setFileId(fileInfo.getId());
            upload.setFileDetailsId(latest.getId());
            upload.setFileName(fileInfo.getFileName());
            upload.setFileDetailsDescription("WebDAV");
            upload.setDescription("WebDAV");
            upload.setVersion(extExistsInLatest ? fileInfo.getLastVersion() + 1 : fileInfo.getLastVersion());
            upload.setType(extExistsInLatest ? "version" : "format");
            upload.setFileNameWithoutExtension(fileInfo.getFileName());
            upload.setMultipartFile(new StoredBody(fileInfo.getFileName() + "." + ext,
                    body.getContentType(), body.getSize(), body));
            // Keep WebDAV lock active until Office sends explicit UNLOCK!
            upload.setReleaseLock(false);
            fileService.createNewFileDetails(upload, principalId);

            return new PutResult(204, fileDetailsRepository.findFirstByFileInfoIdOrderByIdDesc(fileInfo.getId())
                    .map(WebDavService::etagOf).orElse(null));
        }

        requireAuthority(user, PermissionEnum.SAVE_NEW_FILE);
        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(parent.getId());
        dto.setDescription("WebDAV");
        dto.setMultipartFile(body);
        FileDetailsDTO created = fileService.createNewFile(dto, principalId, FileService.PRIVATE);
        return new PutResult(201, "rev-" + created.getId());
    }

    private int addVisibleChildFolders(List<WebDavXml.ResourceProp> out, Folder parent,
                                       List<String> parentSegments, FolderAccess access, int limit) {
        int remaining = limit;
        for (int page = 0; remaining > 0; page++) {
            var children = folderLevels.childrenOf(parent, access, "", page, limit);
            for (Folder child : children) {
                if (remaining == 0) break;
                List<String> segs = appendSegment(parentSegments, child.getName());
                out.add(collectionProp(WebDavXml.encodeHref(MOUNT, segs, true), child.getName(),
                        child.getCreatedAt(), child.getUpdatedAt()));
                remaining--;
            }
            if (!children.hasNext()) break;
        }
        return remaining;
    }

    private int addVisibleFolderFiles(List<WebDavXml.ResourceProp> out, Folder folder,
                                      List<String> folderSegments, FolderAccess access, int principalId, int limit) {
        PageRequest first = PageRequest.of(0, limit, Sort.by("fileName", "id"));
        List<FileInfo> files = access.canRead(folder.getPath())
                ? fileInfoRepository.findByFolderId(folder.getId(), first).getContent()
                : access.holdsOpenedFiles(folder.getPath())
                        ? fileInfoRepository.findOpenedInFolder(folder.getId(), principalId, "", first).getContent()
                        : List.of();
        if (files.isEmpty()) {
            return limit;
        }
        // Who holds each check-out, in one statement and not one for each of them.
        List<Integer> holders = files.stream().map(FileInfo::getCheckedOutBy).filter(Objects::nonNull).map(User::getId).distinct().toList();
        if (!holders.isEmpty()) {
            userRepository.findAllById(holders);
        }
        List<Integer> fileIds = files.stream().map(FileInfo::getId).toList();
        Map<Integer, List<FileDetails>> revsByFile = new LinkedHashMap<>();
        for (FileDetails fd : fileDetailsRepository.findNewestOfEachFormat(fileIds)) {
            revsByFile.computeIfAbsent(fd.getFileInfo().getId(), k -> new ArrayList<>()).add(fd);
        }

        int remaining = limit;
        for (FileInfo fi : files) {
            if (remaining <= 0) {
                break;
            }
            // Latest revision per format (extension) — e.g., report.pdf and report.docx appear side by side.
            for (FileDetails latest : revsByFile.getOrDefault(fi.getId(), List.of())) {
                if (remaining <= 0) {
                    break;
                }
                out.add(fileProp(appendSegment(folderSegments, latest.getFileName()), fi, latest, principalId));
                remaining--;
            }
        }
        return remaining;
    }

    private WebDavXml.ResourceProp fileProp(List<String> segments, FileInfo fi, FileDetails rev, int principalId) {
        String href = WebDavXml.encodeHref(MOUNT, segments, false);
        FileLockDTO lockDto = fileLockService.viewOf(fi, principalId);
        WebDavXml.ActiveLock activeLock = null;
        if (lockDto.heldByCurrentUser() && lockDto.lockToken() != null) {
            long sec = lockDto.expiresAt() == null ? properties.defaultLockSeconds()
                    : Math.max(60L, Duration.between(Instant.now(clock), lockDto.expiresAt()).getSeconds());
            activeLock = new WebDavXml.ActiveLock(lockDto.lockToken(), lockDto.lockedByUsername(), sec, href);
        }
        Instant modified = rev.getUpdatedAt() != null ? rev.getUpdatedAt() : rev.getCreatedAt();
        return new WebDavXml.ResourceProp(href, rev.getFileName(), false, rev.getFileSize(),
                rev.getContentType() != null ? rev.getContentType() : "application/octet-stream",
                etagOf(rev), rev.getCreatedAt(), modified, activeLock);
    }

    private WebDavXml.ResourceProp truncatedNote(List<String> segments) {
        Instant now = Instant.now(clock);
        return new WebDavXml.ResourceProp(
                WebDavXml.encodeHref(MOUNT, appendSegment(segments, TRUNCATED_NOTE_NAME), false), TRUNCATED_NOTE_NAME, false,
                0L, "text/plain; charset=utf-8", "truncated-note", now, now, null);
    }

    private static WebDavXml.ResourceProp collectionProp(String href, String name, Instant created, Instant updated) {
        return new WebDavXml.ResourceProp(href, name, true, null, null, null,
                created, updated != null ? updated : created, null);
    }

    private Folder resolveParentFolder(List<String> segments, FolderAccess access) {
        Folder current = folderService.root();
        for (int i = 0; i < segments.size() - 1; i++) {
            String seg = segments.get(i);
            Folder next = folderRepository.findByParentIdAndNameIgnoreCase(current.getId(), seg)
                    // One answer for missing and hidden: another would say that a hidden folder is there.
                    .filter(folder -> folderAccessService.visibleInExplorer(access, folder))
                    .orElseThrow(MissingParentException::new);
            current = next;
        }
        return current;
    }

    private ResolvedTarget resolveTarget(List<String> segments, UserDetailsImpl user, FolderAccess access) {
        Folder current = folderService.root();
        for (int i = 0; i < segments.size(); i++) {
            String seg = segments.get(i);
            boolean last = (i == segments.size() - 1);
            Optional<Folder> childFolder = folderRepository.findByParentIdAndNameIgnoreCase(current.getId(), seg);
            if (childFolder.isPresent()) {
                Folder f = childFolder.get();
                if (!folderAccessService.visibleInExplorer(access, f)) {
                    return null;
                }
                if (last) {
                    return ResolvedTarget.ofFolder(current, f);
                }
                current = f;
                continue;
            }
            if (!last) {
                return null;
            }
            boolean readable = access.canRead(current.getPath());
            if (!readable && !access.holdsOpenedFiles(current.getPath())) {
                return null;
            }
            // In a folder the reader may only walk into, a file is there only when it was given to them (roadmap 13.25):
            // the others are answered as names nobody has.
            Optional<FileInfo> fi = findFileByExactFileName(current.getId(), seg)
                    .filter(file -> readable || folderAccessService.allowsOpening(access, file, user.getId()));
            if (fi.isEmpty()) {
                if (!canUseScratch(user, access, current)) return null;
                Folder parent = current;
                return scratchStore.find(user.getId(), parent.getId(), seg)
                        .map(entry -> ResolvedTarget.ofScratch(parent, entry)).orElse(null);
            }
            String ext = extensionOf(seg);
            Optional<FileDetails> rev = fi.get().getFileDetailsList().stream()
                    .filter(fd -> fd.getFileExtension().equalsIgnoreCase(ext))
                    .max(Comparator.comparingInt(FileDetails::getVersion).thenComparingInt(FileDetails::getId));
            Folder parentFolder = current;
            return rev.map(fileDetails -> ResolvedTarget.ofFile(parentFolder, fi.get(), fileDetails)).orElse(null);
        }
        return null;
    }

    private Optional<FileInfo> findFileByExactFileName(int folderId, String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0 || dot == fileName.length() - 1) {
            return Optional.empty();
        }
        String baseName = fileName.substring(0, dot);
        String ext = fileName.substring(dot + 1);
        return fileInfoRepository.findByFolderIdAndFileNameWithDetails(folderId, baseName)
                .filter(fi -> fi.getFileDetailsList().stream()
                        .anyMatch(fd -> fd.getFileExtension().equalsIgnoreCase(ext)));
    }

    private static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return (dot <= 0 || dot == fileName.length() - 1) ? "" : fileName.substring(dot + 1);
    }

    private static String etagOf(FileDetails rev) {
        return rev.getChecksumSha256() != null ? rev.getChecksumSha256().substring(0, Math.min(16, rev.getChecksumSha256().length()))
                : "rev-" + rev.getId();
    }

    private static List<String> appendSegment(List<String> base, String seg) {
        List<String> next = new ArrayList<>(base.size() + 1);
        next.addAll(base);
        next.add(seg);
        return next;
    }

    private static void requireAuthority(UserDetailsImpl user, PermissionEnum required) {
        requireAnyAuthority(user, required);
    }

    private static void requireAnyAuthority(UserDetailsImpl user, PermissionEnum... required) {
        if (!hasAnyAuthority(user, required)) {
            throw new AccessDeniedException("missing WebDAV operation permission");
        }
    }

    private static boolean hasAnyAuthority(UserDetailsImpl user, PermissionEnum... required) {
        return user.getAuthorities().stream().anyMatch(a ->
                PermissionEnum.ADMIN.name().equals(a.getAuthority())
                        || java.util.Arrays.stream(required).anyMatch(p -> p.name().equals(a.getAuthority())));
    }

    private record ResolvedTarget(Folder parentFolder, Folder folder, FileInfo fileInfo,
                                  FileDetails revision, WebDavScratchStore.ScratchEntry scratch) {
        boolean isFolder() { return folder != null; }
        boolean isScratch() { return scratch != null; }
        static ResolvedTarget ofFolder(Folder parent, Folder f) { return new ResolvedTarget(parent, f, null, null, null); }
        static ResolvedTarget ofFile(Folder parent, FileInfo fi, FileDetails rev) { return new ResolvedTarget(parent, null, fi, rev, null); }
        static ResolvedTarget ofScratch(Folder parent, WebDavScratchStore.ScratchEntry se) { return new ResolvedTarget(parent, null, null, null, se); }
    }

    /** RFC 4918 412 Precondition Failed exception (e.g., Overwrite: F on existing target). */
    public static final class PreconditionFailedException extends RuntimeException {
        public PreconditionFailedException(String message) { super(message); }
    }

    /** Bytes that are already stored - a scratch file, a revision - as the upload path takes them; never in memory. */
    private record StoredBody(String originalFilename, String contentType, long size, InputStreamSource source)
            implements MultipartFile {

        @Override public String getName() { return "multipartFile"; }
        @Override public String getOriginalFilename() { return originalFilename; }
        @Override public String getContentType() { return contentType != null ? contentType : "application/octet-stream"; }
        @Override public boolean isEmpty() { return size == 0; }
        @Override public long getSize() { return size; }
        @Override public InputStream getInputStream() throws IOException { return source.getInputStream(); }

        /** Part of the interface; the upload path never asks for it. */
        @Override
        public byte[] getBytes() throws IOException {
            try (InputStream in = getInputStream()) {
                return in.readAllBytes();
            }
        }

        @Override
        public void transferTo(File dest) throws IOException {
            try (InputStream in = getInputStream()) {
                Files.copy(in, dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }
}

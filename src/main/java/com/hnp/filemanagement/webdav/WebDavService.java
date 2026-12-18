package com.hnp.filemanagement.webdav;

import com.hnp.filemanagement.file.domain.DownloadChannel;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileDownloadDTO;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileLockDTO;
import com.hnp.filemanagement.file.domain.FileLockService;
import com.hnp.filemanagement.file.domain.FileLockedException;
import com.hnp.filemanagement.file.domain.FileNames;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.file.web.DownloadAudit;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Core WebDAV (RFC 4918) operations mapped onto the DMS folder tree, revisions, recycle bin,
 * folder/class access, file check-out locks (13.4), and per-user Office scratch area (roadmap 13.19).
 */
@Service
@Transactional(readOnly = true)
public class WebDavService {

    public static final String MOUNT = "/dav";
    private static final String TRUNCATED_NOTE_NAME = "_MORE_ITEMS_TRUNCATED.txt";

    public record DownloadResult(
            boolean scratch,
            byte[] scratchBytes,
            String fileName,
            String contentType,
            long contentLength,
            String etag,
            Instant lastModified,
            FileDownloadDTO dmsDownload
    ) {}

    public record PutResult(int statusCode, String etag) {}

    public record LockResult(WebDavXml.ActiveLock lock, boolean created) {}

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
    private final Clock clock;

    public WebDavService(FolderRepository folderRepository,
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
                         Clock clock) {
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
        this.clock = clock;
    }

    // ------------------------------------------------------------------ PROPFIND

    public List<WebDavXml.ResourceProp> propfind(List<String> segments, int depth, UserDetailsImpl user) {
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        Folder root = folderService.root();

        if (segments.isEmpty()) {
            List<WebDavXml.ResourceProp> out = new ArrayList<>();
            out.add(collectionProp(WebDavXml.encodeHref(MOUNT, List.of(), true), "Home", root.getCreatedAt(), root.getUpdatedAt()));
            if (depth >= 1) {
                addVisibleChildFolders(out, root, List.of(), access, properties.maxListing());
            }
            return out;
        }

        ResolvedTarget target = resolveTarget(segments, principalId, access);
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
                if (remaining > 0 && access.canRead(folder.getPath())) {
                    remaining = addVisibleFolderFiles(out, folder, segments, principalId, remaining);
                }
                // Show caller's own active scratch/temp files in this folder (never visible to others).
                for (WebDavScratchStore.ScratchEntry se : scratchStore.listForFolder(principalId, folder.getId())) {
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
                    List<String> noteSegs = appendSegment(segments, TRUNCATED_NOTE_NAME);
                    Instant now = Instant.now(clock);
                    out.add(new WebDavXml.ResourceProp(
                            WebDavXml.encodeHref(MOUNT, noteSegs, false), TRUNCATED_NOTE_NAME, false,
                            0L, "text/plain; charset=utf-8", "truncated-note", now, now, null));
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
        ResolvedTarget target = resolveTarget(segments, principalId, access);
        if (target == null || target.isFolder()) {
            throw new ResourceNotFoundException("webdav file not found");
        }
        if (target.isScratch()) {
            try {
                byte[] bytes = scratchStore.readBytes(principalId, target.parentFolder().getId(), target.scratch().name());
                return new DownloadResult(true, bytes, target.scratch().name(), "application/octet-stream",
                        bytes.length, "scratch-" + target.scratch().lastModified().toEpochMilli(),
                        target.scratch().lastModified(), null);
            } catch (IOException e) {
                throw new ResourceNotFoundException("scratch file not readable");
            }
        }
        FileDetails rev = target.revision();
        FileDownloadDTO download = fileService.downloadFile(rev.getId(), principalId);
        if (recordDownload) {
            downloadAudit.served(download, DownloadChannel.DAV);
        }
        String etag = etagOf(rev);
        Instant modified = rev.getUpdatedAt() != null ? rev.getUpdatedAt() : rev.getCreatedAt();
        return new DownloadResult(false, null, rev.getFileName(), download.getContentType(),
                rev.getFileSize(), etag, modified, download);
    }

    // ------------------------------------------------------------------ PUT (new file, new version, scratch)

    @Transactional
    public PutResult put(List<String> segments, InputStream body, long contentLength,
                         String contentType, String ifHeader, UserDetailsImpl user) throws IOException {
        if (segments.isEmpty()) {
            throw new InvalidDataException("cannot PUT to root collection");
        }
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        Folder parent = resolveParentFolder(segments, access);
        folderAccessService.requireWriteAccess(access, parent);
        String fileName = segments.get(segments.size() - 1);

        // Office temp/lock files live strictly in the user's private scratch area.
        if (WebDavScratchStore.isScratchName(fileName)) {
            boolean existed = scratchStore.find(principalId, parent.getId(), fileName).isPresent();
            WebDavScratchStore.ScratchEntry saved = scratchStore.put(principalId, parent.getId(), fileName, body, 128L * 1024 * 1024);
            return new PutResult(existed ? 204 : 201, "scratch-" + saved.lastModified().toEpochMilli());
        }

        byte[] bytes = body.readAllBytes();

        // Windows Explorer drag-and-drop sends an initial 0-byte PUT before streaming the real file.
        // Stage 0-byte placeholders in the user's scratch store so magic-byte detection never fails on 0 bytes.
        Optional<FileInfo> existingFile = findFileByExactFileName(parent.getId(), fileName);
        if (bytes.length == 0 && existingFile.isEmpty()) {
            requireAuthority(user, PermissionEnum.SAVE_NEW_FILE);
            WebDavScratchStore.ScratchEntry staged = scratchStore.putBytes(principalId, parent.getId(), fileName, bytes);
            return new PutResult(201, "scratch-" + staged.lastModified().toEpochMilli());
        }

        // Remove any 0-byte placeholder now that real bytes have arrived.
        scratchStore.delete(principalId, parent.getId(), fileName);

        return storeIntoDms(parent, fileName, bytes, contentType, user);
    }

    // ------------------------------------------------------------------ MKCOL

    @Transactional
    public void mkcol(List<String> segments, UserDetailsImpl user) {
        requireAuthority(user, PermissionEnum.REST_CREATE_FOLDER);
        if (segments.isEmpty()) {
            throw new BusinessException("root collection already exists");
        }
        FolderAccess access = folderAccessService.accessFor(user.getId());
        Folder parent = resolveParentFolder(segments, access);
        String name = segments.get(segments.size() - 1);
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
        ResolvedTarget target = resolveTarget(segments, principalId, access);
        if (target == null) {
            throw new ResourceNotFoundException("resource not found");
        }
        if (target.isScratch()) {
            scratchStore.delete(principalId, target.parentFolder().getId(), target.scratch().name());
            return;
        }
        if (target.isFolder()) {
            Folder folder = target.folder();
            boolean hasChildren = !folderRepository.findByParentIdOrderByNameAsc(folder.getId()).isEmpty()
                    || !fileInfoRepository.findByFolderIdIn(List.of(folder.getId())).isEmpty();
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
        fileService.deleteCompleteFileById(target.fileInfo().getId(), principalId);
    }

    // ------------------------------------------------------------------ MOVE (includes Office Safe-Save!)

    @Transactional
    public int move(List<String> sourceSegments, List<String> destSegments,
                    boolean overwrite, UserDetailsImpl user) throws IOException {
        if (sourceSegments.isEmpty() || destSegments.isEmpty()) {
            throw new InvalidDataException("source and destination paths are required");
        }
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        ResolvedTarget source = resolveTarget(sourceSegments, principalId, access);
        if (source == null) {
            throw new ResourceNotFoundException("MOVE source not found");
        }
        Folder destParent = resolveParentFolder(destSegments, access);
        folderAccessService.requireWriteAccess(access, destParent);
        String destName = destSegments.get(destSegments.size() - 1);

        // Case 1: Office backup step — DMS file moved to a scratch temp name (e.g., report.docx -> ~WRL0002.tmp).
        // Copy current revision bytes to user's private scratch instead of deleting/moving the real DMS file!
        if (!source.isFolder() && !source.isScratch() && WebDavScratchStore.isScratchName(destName)) {
            fileLockService.requireNotLockedByOther(source.fileInfo(), principalId);
            FileDownloadDTO dl = fileService.downloadFile(source.revision().getId(), principalId);
            try (InputStream in = dl.getResource().getInputStream()) {
                scratchStore.putBytes(principalId, destParent.getId(), destName, in.readAllBytes());
            }
            return 201;
        }

        // Case 2: Office commit step — Scratch temp file moved onto a real DMS file (e.g., ~WRL0001.tmp -> report.docx).
        // Commit bytes as ONE new DMS version (preserving file_info.id, external_id, history, and lock)!
        if (source.isScratch() && !WebDavScratchStore.isScratchName(destName)) {
            byte[] bytes = scratchStore.readBytes(principalId, source.parentFolder().getId(), source.scratch().name());
            Optional<FileInfo> existing = findFileByExactFileName(destParent.getId(), destName);
            if (existing.isPresent() && !overwrite) {
                throw new PreconditionFailedException("destination already exists and Overwrite: F");
            }
            PutResult res = storeIntoDms(destParent, destName, bytes, null, user);
            scratchStore.delete(principalId, source.parentFolder().getId(), source.scratch().name());
            return res.statusCode();
        }

        // Case 3: Scratch -> Scratch
        if (source.isScratch() && WebDavScratchStore.isScratchName(destName)) {
            byte[] bytes = scratchStore.readBytes(principalId, source.parentFolder().getId(), source.scratch().name());
            scratchStore.putBytes(principalId, destParent.getId(), destName, bytes);
            scratchStore.delete(principalId, source.parentFolder().getId(), source.scratch().name());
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

        // Case 5: DMS File -> DMS File (move across folders; if renamed, create copy + move old to bin)
        FileInfo srcFile = source.fileInfo();
        String destBase = FileNames.withoutExtension(destName);
        boolean sameParent = srcFile.getFolder().getId().equals(destParent.getId());
        if (!sameParent && srcFile.getFileName().equals(destBase)) {
            requireAuthority(user, PermissionEnum.REST_MOVE_FILE_INFO);
            fileService.moveFile(srcFile.getId(), destParent.getId(), principalId);
            return 204;
        }

        // Rename of a DMS file: copy latest revision under new name and move original to bin.
        Optional<FileInfo> existingDest = findFileByExactFileName(destParent.getId(), destName);
        if (existingDest.isPresent() && !overwrite) {
            throw new PreconditionFailedException("destination already exists and Overwrite: F");
        }
        requireAuthority(user, PermissionEnum.REST_DELETE_FILE_INFO);
        FileDownloadDTO dl = fileService.downloadFile(source.revision().getId(), principalId);
        byte[] bytes;
        try (InputStream in = dl.getResource().getInputStream()) {
            bytes = in.readAllBytes();
        }
        PutResult stored = storeIntoDms(destParent, destName, bytes, dl.getContentType(), user);
        fileService.deleteCompleteFileById(srcFile.getId(), principalId);
        return stored.statusCode();
    }

    // ------------------------------------------------------------------ COPY

    @Transactional
    public int copy(List<String> sourceSegments, List<String> destSegments,
                    boolean overwrite, UserDetailsImpl user) throws IOException {
        if (sourceSegments.isEmpty() || destSegments.isEmpty()) {
            throw new InvalidDataException("source and destination paths are required");
        }
        requireAuthority(user, PermissionEnum.DOWNLOAD_FILE);
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        ResolvedTarget source = resolveTarget(sourceSegments, principalId, access);
        if (source == null || source.isFolder()) {
            throw new ResourceNotFoundException("COPY source file not found");
        }
        Folder destParent = resolveParentFolder(destSegments, access);
        folderAccessService.requireWriteAccess(access, destParent);
        String destName = destSegments.get(destSegments.size() - 1);

        if (findFileByExactFileName(destParent.getId(), destName).isPresent() && !overwrite) {
            throw new PreconditionFailedException("destination already exists and Overwrite: F");
        }

        byte[] bytes;
        String contentType;
        if (source.isScratch()) {
            bytes = scratchStore.readBytes(principalId, source.parentFolder().getId(), source.scratch().name());
            contentType = "application/octet-stream";
        } else {
            FileDownloadDTO dl = fileService.downloadFile(source.revision().getId(), principalId);
            try (InputStream in = dl.getResource().getInputStream()) {
                bytes = in.readAllBytes();
            }
            contentType = dl.getContentType();
        }
        PutResult res = storeIntoDms(destParent, destName, bytes, contentType, user);
        return res.statusCode();
    }

    // ------------------------------------------------------------------ LOCK / UNLOCK (integrated with 13.4!)

    @Transactional
    public LockResult lock(List<String> segments, Integer timeoutSeconds, String ifHeader, UserDetailsImpl user) {
        if (segments.isEmpty()) {
            throw new InvalidDataException("cannot lock root collection");
        }
        requireAuthority(user, PermissionEnum.CHECK_OUT_FILE);
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        String href = WebDavXml.encodeHref(MOUNT, segments, false);
        int effectiveSeconds = timeoutSeconds != null && timeoutSeconds > 0
                ? Math.min(timeoutSeconds, 86400) : properties.defaultLockSeconds();

        ResolvedTarget target = resolveTarget(segments, principalId, access);
        if (target == null) {
            // Office/Windows sometimes LOCKs a scratch or new file path before PUT.
            Folder parent = resolveParentFolder(segments, access);
            folderAccessService.requireWriteAccess(access, parent);
            String name = segments.get(segments.size() - 1);
            String token = scratchStore.lock(principalId, parent.getId(), name);
            return new LockResult(new WebDavXml.ActiveLock(token, user.getUsername(), effectiveSeconds, href), true);
        }
        if (target.isScratch()) {
            String token = scratchStore.lock(principalId, target.parentFolder().getId(), target.scratch().name());
            return new LockResult(new WebDavXml.ActiveLock(token, user.getUsername(), effectiveSeconds, href), false);
        }
        if (target.isFolder()) {
            throw new InvalidDataException("locking collections is not supported");
        }

        int hours = Math.max(1, (int) Math.ceil(effectiveSeconds / 3600.0));
        FileLockDTO lockDto = fileLockService.checkOut(target.fileInfo().getId(), hours, "WebDAV", principalId);
        long remainingSec = lockDto.expiresAt() == null ? effectiveSeconds
                : Math.max(60L, Duration.between(Instant.now(clock), lockDto.expiresAt()).getSeconds());
        return new LockResult(new WebDavXml.ActiveLock(lockDto.lockToken(), user.getUsername(), remainingSec, href), false);
    }

    @Transactional
    public void unlock(List<String> segments, String lockTokenHeader, UserDetailsImpl user) {
        if (segments.isEmpty()) {
            return;
        }
        requireAuthority(user, PermissionEnum.CHECK_OUT_FILE);
        int principalId = user.getId();
        FolderAccess access = folderAccessService.accessFor(principalId);
        ResolvedTarget target = resolveTarget(segments, principalId, access);
        if (target == null) {
            Folder parent = resolveParentFolder(segments, access);
            scratchStore.unlock(principalId, parent.getId(), segments.get(segments.size() - 1));
            return;
        }
        if (target.isScratch()) {
            scratchStore.unlock(principalId, target.parentFolder().getId(), target.scratch().name());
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
        if (sentToken != null && status.lockToken() != null && !sentToken.equals(status.lockToken())) {
            throw new PreconditionFailedException("lock token mismatch");
        }
        fileLockService.checkIn(target.fileInfo().getId(), principalId);
    }

    // ------------------------------------------------------------------ internals

    private PutResult storeIntoDms(Folder parent, String fileName, byte[] bytes,
                                   String contentType, UserDetailsImpl user) {
        int principalId = user.getId();
        String baseName = FileNames.withoutExtension(fileName);
        String ext = extensionOf(fileName);
        MultipartFile multipart = new ByteArrayMultipartFile(fileName, contentType, bytes);

        Optional<FileInfo> existing = fileInfoRepository.findByFolderIdAndFileNameWithDetails(parent.getId(), baseName);
        if (existing.isPresent()) {
            requireAuthority(user, PermissionEnum.SAVE_NEW_FILE_DETAILS);
            FileInfo fileInfo = existing.get();
            List<FileDetails> revs = fileDetailsRepository.findByFileInfoIdIn(List.of(fileInfo.getId()));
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
            upload.setMultipartFile(new ByteArrayMultipartFile(fileInfo.getFileName() + "." + ext, contentType, bytes));
            // Keep WebDAV lock active until Office sends explicit UNLOCK!
            upload.setReleaseLock(false);
            fileService.createNewFileDetails(upload, principalId);

            FileDetails newest = fileDetailsRepository.findByFileInfoIdIn(List.of(fileInfo.getId())).stream()
                    .max(Comparator.comparingInt(FileDetails::getVersion).thenComparingInt(FileDetails::getId))
                    .orElse(latest);
            return new PutResult(204, etagOf(newest));
        }

        requireAuthority(user, PermissionEnum.SAVE_NEW_FILE);
        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(parent.getId());
        dto.setDescription("WebDAV");
        dto.setMultipartFile(multipart);
        FileDetailsDTO created = fileService.createNewFile(dto, principalId, FileService.PRIVATE);
        return new PutResult(201, "rev-" + created.getId());
    }

    private int addVisibleChildFolders(List<WebDavXml.ResourceProp> out, Folder parent,
                                       List<String> parentSegments, FolderAccess access, int limit) {
        int remaining = limit;
        for (Folder child : folderRepository.findByParentIdOrderByNameAsc(parent.getId())) {
            if (remaining <= 0) {
                break;
            }
            if (child.getPath() == null || child.getPath().startsWith("/0/")) {
                continue;
            }
            if (!access.visible(child.getPath())) {
                continue;
            }
            List<String> segs = appendSegment(parentSegments, child.getName());
            out.add(collectionProp(WebDavXml.encodeHref(MOUNT, segs, true), child.getName(),
                    child.getCreatedAt(), child.getUpdatedAt()));
            remaining--;
        }
        return remaining;
    }

    private int addVisibleFolderFiles(List<WebDavXml.ResourceProp> out, Folder folder,
                                      List<String> folderSegments, int principalId, int limit) {
        List<FileInfo> files = fileInfoRepository.findByFolderIdIn(List.of(folder.getId()));
        if (files.isEmpty()) {
            return limit;
        }
        List<Integer> fileIds = files.stream().map(FileInfo::getId).toList();
        Map<Integer, List<FileDetails>> revsByFile = new LinkedHashMap<>();
        for (FileDetails fd : fileDetailsRepository.findByFileInfoIdIn(fileIds)) {
            revsByFile.computeIfAbsent(fd.getFileInfo().getId(), k -> new ArrayList<>()).add(fd);
        }

        int remaining = limit;
        for (FileInfo fi : files) {
            if (remaining <= 0) {
                break;
            }
            // Latest revision per format (extension) — e.g., report.pdf and report.docx appear side by side.
            Map<String, FileDetails> newestByExt = new LinkedHashMap<>();
            for (FileDetails fd : revsByFile.getOrDefault(fi.getId(), List.of())) {
                String extKey = fd.getFileExtension().toLowerCase(Locale.ROOT);
                FileDetails current = newestByExt.get(extKey);
                if (current == null
                        || fd.getVersion() > current.getVersion()
                        || (fd.getVersion().equals(current.getVersion()) && fd.getId() > current.getId())) {
                    newestByExt.put(extKey, fd);
                }
            }
            for (FileDetails latest : newestByExt.values()) {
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
        FileLockDTO lockDto = fileLockService.statusOf(fi.getId(), principalId);
        WebDavXml.ActiveLock activeLock = null;
        if (lockDto.locked() && lockDto.lockToken() != null) {
            long sec = lockDto.expiresAt() == null ? properties.defaultLockSeconds()
                    : Math.max(60L, Duration.between(Instant.now(clock), lockDto.expiresAt()).getSeconds());
            activeLock = new WebDavXml.ActiveLock(lockDto.lockToken(), lockDto.lockedByUsername(), sec, href);
        }
        Instant modified = rev.getUpdatedAt() != null ? rev.getUpdatedAt() : rev.getCreatedAt();
        return new WebDavXml.ResourceProp(href, rev.getFileName(), false, rev.getFileSize(),
                rev.getContentType() != null ? rev.getContentType() : "application/octet-stream",
                etagOf(rev), rev.getCreatedAt(), modified, activeLock);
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
                    .orElseThrow(() -> new ResourceNotFoundException("parent folder not found: " + seg));
            if (!access.visible(next.getPath())) {
                throw new AccessDeniedException("no access to folder: " + seg);
            }
            current = next;
        }
        return current;
    }

    private ResolvedTarget resolveTarget(List<String> segments, int principalId, FolderAccess access) {
        Folder current = folderService.root();
        for (int i = 0; i < segments.size(); i++) {
            String seg = segments.get(i);
            boolean last = (i == segments.size() - 1);
            Optional<Folder> childFolder = folderRepository.findByParentIdAndNameIgnoreCase(current.getId(), seg);
            if (childFolder.isPresent()) {
                Folder f = childFolder.get();
                if (!access.visible(f.getPath())) {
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
            // Check user's private scratch area first for temp/0-byte placeholders
            Optional<WebDavScratchStore.ScratchEntry> scratch = scratchStore.find(principalId, current.getId(), seg);
            if (scratch.isPresent()) {
                return ResolvedTarget.ofScratch(current, scratch.get());
            }
            // Otherwise resolve DMS file + format inside current folder
            if (!access.canRead(current.getPath())) {
                return null;
            }
            Optional<FileInfo> fi = findFileByExactFileName(current.getId(), seg);
            if (fi.isEmpty()) {
                return null;
            }
            String ext = extensionOf(seg);
            Optional<FileDetails> rev = fileDetailsRepository.findByFileInfoIdIn(List.of(fi.get().getId())).stream()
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
                .filter(fi -> fileDetailsRepository.findByFileInfoIdIn(List.of(fi.getId())).stream()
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
        boolean ok = user.getAuthorities().stream().anyMatch(a ->
                required.name().equals(a.getAuthority()) || PermissionEnum.ADMIN.name().equals(a.getAuthority()));
        if (!ok) {
            throw new AccessDeniedException("missing permission " + required.name());
        }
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

    private static final class ByteArrayMultipartFile implements MultipartFile {
        private final String originalFilename;
        private final String contentType;
        private final byte[] bytes;

        private ByteArrayMultipartFile(String originalFilename, String contentType, byte[] bytes) {
            this.originalFilename = originalFilename;
            this.contentType = contentType != null ? contentType : "application/octet-stream";
            this.bytes = bytes == null ? new byte[0] : bytes;
        }

        @Override public String getName() { return "multipartFile"; }
        @Override public String getOriginalFilename() { return originalFilename; }
        @Override public String getContentType() { return contentType; }
        @Override public boolean isEmpty() { return bytes.length == 0; }
        @Override public long getSize() { return bytes.length; }
        @Override public byte[] getBytes() { return bytes.clone(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        @Override public void transferTo(File dest) throws IOException { Files.write(dest.toPath(), bytes); }
    }
}

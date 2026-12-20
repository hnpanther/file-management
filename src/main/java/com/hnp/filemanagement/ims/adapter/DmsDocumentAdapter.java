package com.hnp.filemanagement.ims.adapter;

import com.hnp.filemanagement.file.domain.DownloadChannel;
import com.hnp.filemanagement.file.domain.DownloadEvent;
import com.hnp.filemanagement.file.domain.DownloadRecorder;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileDownloadDTO;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.file.domain.FileNames;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * In-process adapter implementing {@link ImsDocumentPort} against the host DMS services.
 *
 * <p>This class is the sole bridge from IMS into {@code file/} and {@code folder/}. If IMS is ever
 * extracted into its own microservice, only this adapter is replaced by an HTTP/gRPC client.
 */
@Component
@Transactional(readOnly = true)
public class DmsDocumentAdapter implements ImsDocumentPort {

    private static final String BIN_PREFIX = "/0/";

    private final ImsTrashPurgeGuard references;
    private final FileService fileService;
    private final FileInfoRepository fileInfoRepository;
    private final FileDetailsRepository fileDetailsRepository;
    private final FolderService folderService;
    private final FolderRepository folderRepository;
    private final FolderAccessService folderAccessService;
    private final AppSettingService appSettingService;
    private final DownloadRecorder downloadRecorder;
    private final UserRepository userRepository;
    private final Clock clock;

    public DmsDocumentAdapter(ImsTrashPurgeGuard references,
                              FileService fileService,
                              FileInfoRepository fileInfoRepository,
                              FileDetailsRepository fileDetailsRepository,
                              FolderService folderService,
                              FolderRepository folderRepository,
                              FolderAccessService folderAccessService,
                              AppSettingService appSettingService,
                              DownloadRecorder downloadRecorder,
                              UserRepository userRepository,
                              Clock clock) {
        this.references = references;
        this.fileService = fileService;
        this.fileInfoRepository = fileInfoRepository;
        this.fileDetailsRepository = fileDetailsRepository;
        this.folderService = folderService;
        this.folderRepository = folderRepository;
        this.folderAccessService = folderAccessService;
        this.appSettingService = appSettingService;
        this.downloadRecorder = downloadRecorder;
        this.userRepository = userRepository;
        this.clock = clock;
    }

    @Override
    public DocumentRef requireReadable(int fileInfoId, Integer fileDetailsId, int principalId) {
        FileInfo file = fileInfoRepository.findByIdWithFolderAndCreator(fileInfoId)
                .orElseThrow(() -> new ResourceNotFoundException("file not found, id=" + fileInfoId));
        FolderAccess access = folderAccessService.accessFor(principalId);
        folderAccessService.requireReadAccess(access, file);

        FileDetails revision = null;
        if (fileDetailsId != null) {
            revision = fileDetailsRepository.findById(fileDetailsId)
                    .orElseThrow(() -> new ResourceNotFoundException("file revision not found, id=" + fileDetailsId));
            if (revision.getFileInfo() == null || !revision.getFileInfo().getId().equals(fileInfoId)) {
                throw new InvalidDataException("revision id=" + fileDetailsId + " does not belong to file id=" + fileInfoId);
            }
        }
        return toAccessibleRef(file, revision);
    }

    @Override
    public DocumentRef resolveForViewer(Integer fileInfoId, Integer fileDetailsId, int principalId) {
        if (fileInfoId == null && fileDetailsId == null) {
            return new DocumentRef(null, null, null, null, null, null, false, false);
        }
        FileDetails revision = fileDetailsId == null ? null
                : fileDetailsRepository.findById(fileDetailsId).orElse(null);
        Integer effectiveFileId = fileInfoId != null ? fileInfoId
                : (revision != null && revision.getFileInfo() != null ? revision.getFileInfo().getId() : null);
        if (effectiveFileId == null) {
            return new DocumentRef(fileInfoId, fileDetailsId, null, null, null, null, false, false);
        }

        FileInfo file = fileInfoRepository.findByIdWithFolderAndCreator(effectiveFileId).orElse(null);
        if (file == null) {
            return new DocumentRef(effectiveFileId, fileDetailsId, null, null, null, null, false, false);
        }
        boolean inTrash = file.getFolder() != null && file.getFolder().getPath() != null
                && file.getFolder().getPath().startsWith(BIN_PREFIX);
        if (inTrash) {
            return new DocumentRef(effectiveFileId, fileDetailsId, null, null, null, null, true, false);
        }

        FolderAccess access = folderAccessService.accessFor(principalId);
        if (!folderAccessService.allowsRead(access, file)) {
            // DOC-LINK rule: never disclose filename, folder, or revision metadata to unauthorized readers.
            return new DocumentRef(effectiveFileId, fileDetailsId, null, null, null, null, false, false);
        }
        return toAccessibleRef(file, revision);
    }

    @Override
    public DocumentRef resolveControlledForViewer(Integer fileInfoId, Integer fileDetailsId, int principalId) {
        if (fileInfoId == null && fileDetailsId == null) {
            return new DocumentRef(null, null, null, null, null, null, false, false);
        }
        FileDetails revision = fileDetailsId == null ? null
                : fileDetailsRepository.findById(fileDetailsId).orElse(null);
        Integer effectiveFileId = fileInfoId != null ? fileInfoId
                : (revision != null && revision.getFileInfo() != null ? revision.getFileInfo().getId() : null);
        if (effectiveFileId == null) {
            return new DocumentRef(fileInfoId, fileDetailsId, null, null, null, null, false, false);
        }
        FileInfo file = fileInfoRepository.findByIdWithFolderAndCreator(effectiveFileId).orElse(null);
        if (file == null) {
            return new DocumentRef(effectiveFileId, fileDetailsId, null, null, null, null, false, false);
        }
        boolean inTrash = file.getFolder() != null && file.getFolder().getPath() != null
                && file.getFolder().getPath().startsWith(BIN_PREFIX);
        if (inTrash) {
            return new DocumentRef(effectiveFileId, fileDetailsId, null, null, null, null, true, false);
        }
        if (isInsideImsRoot(file.getFolder())
                || folderAccessService.allowsRead(folderAccessService.accessFor(principalId), file)) {
            return toAccessibleRef(file, revision);
        }
        return new DocumentRef(effectiveFileId, fileDetailsId, null, null, null, null, false, false);
    }

    @Override
    public byte[] readRevisionBytes(int fileDetailsId, int principalId) {
        FileDownloadDTO download = fileService.downloadFile(fileDetailsId, principalId);
        try (InputStream in = download.getResource().getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new BusinessException("could not read stored revision bytes, id=" + fileDetailsId);
        }
    }

    @Override
    public DownloadedDocument downloadControlledRevision(int fileDetailsId, int principalId) {
        FileDetails details = fileDetailsRepository.findByIdWithFileInfo(fileDetailsId)
                .orElseThrow(() -> new ResourceNotFoundException("file revision not found, id=" + fileDetailsId));
        FileInfo file = details.getFileInfo();
        boolean insideIms = file != null && isInsideImsRoot(file.getFolder());
        FileDownloadDTO download = insideIms
                ? fileService.downloadViaShareLink(fileDetailsId)
                : fileService.downloadFile(fileDetailsId, principalId);
        byte[] bytes;
        try (InputStream in = download.getResource().getInputStream()) {
            bytes = in.readAllBytes();
        } catch (IOException e) {
            throw new BusinessException("could not read stored revision bytes, id=" + fileDetailsId);
        }
        String username = userRepository.findById(principalId).map(u -> u.getUsername()).orElse(null);
        downloadRecorder.record(new DownloadEvent(
                Instant.now(clock),
                DownloadChannel.PAGE,
                file != null ? file.getId() : 0,
                fileDetailsId,
                download.getFileName(),
                details.getVersion(),
                file != null && file.getFolder() != null ? file.getFolder().getId() : null,
                principalId,
                username,
                null,
                null,
                null
        ));
        return new DownloadedDocument(
                download.getFileName(),
                download.getContentType() != null ? download.getContentType() : "application/octet-stream",
                bytes
        );
    }

    @Override
    @Transactional
    public StoredDocument storeGeneratedFile(int folderId, String fileNameWithExt, String contentType,
                                             byte[] content, String description, int principalId) {
        return storeGeneratedFile(folderId, fileNameWithExt, contentType, content, description, false, principalId);
    }

    @Override
    @Transactional
    public StoredDocument storeGeneratedFile(int folderId, String fileNameWithExt, String contentType,
                                             byte[] content, String description, boolean hiddenFromSearch, int principalId) {
        MultipartFile multipart = new InMemoryMultipartFile("multipartFile", fileNameWithExt, contentType, content);
        String baseName = FileNames.withoutExtension(fileNameWithExt);
        Folder targetFolder = folderRepository.findById(folderId).orElse(null);
        boolean insideIms = isInsideImsRoot(targetFolder);

        Optional<FileInfo> existing = fileInfoRepository.findByFolderIdAndFileNameWithDetails(folderId, baseName);
        if (existing.isPresent()) {
            FileInfo fileInfo = existing.get();
            FileDetails latest = fileDetailsRepository.findByFileInfoIdIn(List.of(fileInfo.getId())).stream()
                    .max(Comparator.comparingInt(FileDetails::getVersion).thenComparingInt(FileDetails::getId))
                    .orElseThrow(() -> new BusinessException("existing file has no revisions, id=" + fileInfo.getId()));
            FileUploadDTO upload = new FileUploadDTO();
            upload.setFileId(fileInfo.getId());
            upload.setFileDetailsId(latest.getId());
            upload.setFileName(fileInfo.getFileName());
            upload.setFileDetailsDescription(description != null ? description : "");
            upload.setDescription(description);
            upload.setVersion(fileInfo.getLastVersion() + 1);
            upload.setType("version");
            upload.setFileNameWithoutExtension(fileInfo.getFileName());
            upload.setMultipartFile(multipart);
            upload.setReleaseLock(false);
            if (insideIms) {
                fileService.createNewFileDetailsManaged(upload, principalId);
            } else {
                fileService.createNewFileDetails(upload, principalId);
            }
            fileInfo.setSearchHidden(hiddenFromSearch);

            FileDetails newest = fileDetailsRepository.findByFileInfoIdIn(List.of(fileInfo.getId())).stream()
                    .max(Comparator.comparingInt(FileDetails::getVersion).thenComparingInt(FileDetails::getId))
                    .orElseThrow();
            return new StoredDocument(fileInfo.getId(), newest.getId(), newest.getFileName(), newest.getVersion());
        }

        return createFile(folderId, multipart, description, hiddenFromSearch, insideIms, principalId);
    }

    @Override
    @Transactional
    public StoredDocument storeNewDraft(int folderId, String name, String contentType, byte[] bytes,
                                        String description, int principalId) {
        MultipartFile multipart = new InMemoryMultipartFile("multipartFile", name, contentType, bytes);
        boolean managed = isInsideImsRoot(folderRepository.findById(folderId).orElse(null));
        return createFile(folderId, multipart, description, true, managed, principalId);
    }

    private StoredDocument createFile(int folderId, MultipartFile multipart, String description,
                                      boolean hiddenFromSearch, boolean insideIms, int principalId) {
        FileInfoDTO create = new FileInfoDTO();
        create.setFolderId(folderId);
        create.setDescription(description != null ? description : "");
        create.setMultipartFile(multipart);
        FileDetailsDTO created = insideIms
                ? fileService.createNewFileManaged(create, principalId, FileService.PRIVATE)
                : fileService.createNewFile(create, principalId, FileService.PRIVATE);
        if (hiddenFromSearch) {
            fileInfoRepository.findById(created.getFileInfoId()).ifPresent(fi -> fi.setSearchHidden(true));
        }
        return new StoredDocument(created.getFileInfoId(), created.getId(), created.getFileName(), created.getVersion());
    }

    @Override
    @Transactional
    public void setFileSearchHidden(int fileInfoId, boolean hidden) {
        fileInfoRepository.findById(fileInfoId).ifPresent(fi -> fi.setSearchHidden(hidden));
    }

    @Override
    @Transactional
    public void retireDraft(int folderId, String baseName, int fileDetailsId, int principalId) {
        fileInfoRepository.findByFolderIdAndFileNameWithDetails(folderId, baseName)
                .filter(file -> file.isSearchHidden() && file.getCreatedBy().getId().equals(principalId))
                .filter(file -> file.getFileDetailsList().size() == 1
                        && file.getFileDetailsList().getFirst().getId().equals(fileDetailsId))
                .filter(file -> isInsideImsRoot(file.getFolder()))
                .filter(file -> references.reasonFileCannotBePurged(file.getId()).isEmpty()
                        && references.reasonRevisionCannotBePurged(fileDetailsId).isEmpty())
                .ifPresent(file -> fileService.deleteCompleteFileByIdManaged(file.getId(), principalId));
    }

    @Override
    public List<FolderOption> listWritableFolders(int principalId) {
        FolderAccess access = folderAccessService.accessFor(principalId);
        List<Folder> candidates = folderRepository.findAll(Sort.by("path"));
        List<Folder> writable = candidates.stream()
                .filter(f -> f.getPath() != null && !f.getPath().startsWith(BIN_PREFIX))
                .filter(FolderService::acceptsFiles)
                .filter(f -> access.canWrite(f.getPath()))
                .limit(200)
                .toList();
        Map<Integer, List<Folder>> ancestry = folderService.ancestryOf(writable);
        List<FolderOption> result = new ArrayList<>(writable.size());
        for (Folder f : writable) {
            String label = ancestry.getOrDefault(f.getId(), List.of(f)).stream()
                    .map(a -> a.getDisplayName() != null && !a.getDisplayName().isBlank() ? a.getDisplayName() : a.getName())
                    .collect(Collectors.joining(" / "));
            result.add(new FolderOption(f.getId(), f.getName(), label));
        }
        return result;
    }

    @Override
    public List<DocumentRef> listReadableFiles(String query, int principalId, int limit) {
        FolderAccess access = folderAccessService.accessFor(principalId);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<FileInfo> candidates = fileInfoRepository.findAll(
                PageRequest.of(0, bounded * 3, Sort.by(Sort.Direction.DESC, "id"))).getContent();
        String filter = query == null ? "" : query.trim().toLowerCase();
        List<FileInfo> matched = new ArrayList<>();
        for (FileInfo f : candidates) {
            FileInfo loaded = fileInfoRepository.findByIdWithFolderAndCreator(f.getId()).orElse(null);
            if (loaded == null || loaded.getFolder() == null || loaded.getFolder().getPath().startsWith(BIN_PREFIX)) {
                continue;
            }
            if (!folderAccessService.allowsRead(access, loaded)) {
                continue;
            }
            if (!filter.isEmpty() && (loaded.getFileName() == null
                    || !loaded.getFileName().toLowerCase().contains(filter))) {
                continue;
            }
            matched.add(loaded);
            if (matched.size() >= bounded) {
                break;
            }
        }
        if (matched.isEmpty()) {
            return List.of();
        }
        List<Integer> ids = matched.stream().map(FileInfo::getId).toList();
        Map<Integer, FileDetails> latestByFile = fileDetailsRepository.findLatestVersionOf(ids).stream()
                .collect(Collectors.toMap(fd -> fd.getFileInfo().getId(), fd -> fd, (a, b) -> a));
        List<DocumentRef> refs = new ArrayList<>(matched.size());
        for (FileInfo f : matched) {
            refs.add(toAccessibleRef(f, latestByFile.get(f.getId())));
        }
        return refs;
    }

    @Override
    public void requireWritableFolder(int folderId, int principalId) {
        Folder folder = folderAccessService.requireFolder(folderId);
        if (!FolderService.acceptsFiles(folder)) {
            throw new InvalidDataException("folder id=" + folderId + " does not accept files");
        }
        folderAccessService.requireWriteAccess(folderAccessService.accessFor(principalId), folder);
    }

    @Override
    public Optional<String> folderLabelIfReadable(int folderId, int principalId) {
        Folder folder = folderRepository.findById(folderId).orElse(null);
        if (folder == null || folder.getPath() == null || folder.getPath().startsWith(BIN_PREFIX)) {
            return Optional.empty();
        }
        if (!folderAccessService.accessFor(principalId).canRead(folder.getPath())) {
            return Optional.empty();
        }
        String label = folderService.ancestryOf(folder).stream()
                .map(a -> a.getDisplayName() != null && !a.getDisplayName().isBlank() ? a.getDisplayName() : a.getName())
                .collect(Collectors.joining(" / "));
        return Optional.of(label);
    }

    @Override
    public Optional<Integer> configuredImsRootFolderId() {
        return appSettingService.getImsRootFolderId();
    }

    @Override
    public int requireImsRootFolderId() {
        return appSettingService.getImsRootFolderId()
                .orElseThrow(() -> new InvalidDataException(
                        "IMS root folder is not configured in General Settings",
                        "ims.error.imsRootFolderNotConfigured"));
    }

    @Override
    @Transactional
    public Optional<Integer> ensureImsSubfolder(String subfolderName, int principalId) {
        if (subfolderName == null || subfolderName.isBlank()) {
            return appSettingService.getImsRootFolderId();
        }
        return ensureImsHierarchy(List.of(subfolderName), principalId);
    }

    @Override
    @Transactional
    public Optional<Integer> ensureImsHierarchy(List<String> segments, int principalId) {
        Optional<Integer> rootOpt = appSettingService.getImsRootFolderId();
        if (rootOpt.isEmpty()) {
            return Optional.empty();
        }
        int currentId = rootOpt.get();
        if (segments == null || segments.isEmpty()) {
            return Optional.of(currentId);
        }
        for (String raw : segments) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String clean = sanitizeSegment(raw);
            if (clean.isEmpty()) {
                continue;
            }
            Optional<Folder> existing = folderRepository.findByParentIdAndNameIgnoreCase(currentId, clean);
            if (existing.isPresent()) {
                currentId = existing.get().getId();
                continue;
            }
            try {
                currentId = folderService.createManagedSubfolder(currentId, clean, clean, principalId).id();
            } catch (RuntimeException e) {
                // Fall back to deepest existing folder if creation is blocked (e.g. max depth or folder class).
                break;
            }
        }
        return Optional.of(currentId);
    }

    private boolean isInsideImsRoot(Folder folder) {
        if (folder == null || folder.getPath() == null) {
            return false;
        }
        Optional<Integer> rootId = appSettingService.getImsRootFolderId();
        if (rootId.isEmpty()) {
            return false;
        }
        Folder root = folderRepository.findById(rootId.get()).orElse(null);
        return root != null && root.getPath() != null && folder.getPath().startsWith(root.getPath());
    }

    private static String sanitizeSegment(String raw) {
        String s = raw.trim().replaceAll("[\\\\/:*?\"<>|]", "-");
        while (s.endsWith(".") || s.endsWith(" ")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.equals(".") || s.equals("..")) {
            return "";
        }
        return s.length() > 120 ? s.substring(0, 120).trim() : s;
    }

    private DocumentRef toAccessibleRef(FileInfo file, FileDetails revision) {
        String folderPath = file.getFolder() == null ? null
                : folderService.ancestryOf(file.getFolder()).stream()
                        .map(a -> a.getDisplayName() != null && !a.getDisplayName().isBlank() ? a.getDisplayName() : a.getName())
                        .collect(Collectors.joining(" / "));
        String displayName = revision != null ? revision.getFileName() : file.getFileName();
        Integer version = revision != null ? revision.getVersion() : file.getLastVersion();
        String ext = revision != null ? revision.getFileExtension() : null;
        return new DocumentRef(
                file.getId(),
                revision != null ? revision.getId() : null,
                displayName,
                version,
                ext,
                folderPath,
                false,
                true
        );
    }

    /** Lightweight production-safe in-memory MultipartFile for storing generated documents via FileService. */
    private static final class InMemoryMultipartFile implements MultipartFile {
        private final String name;
        private final String originalFilename;
        private final String contentType;
        private final byte[] bytes;

        private InMemoryMultipartFile(String name, String originalFilename, String contentType, byte[] bytes) {
            this.name = name;
            this.originalFilename = originalFilename;
            this.contentType = contentType;
            this.bytes = bytes == null ? new byte[0] : bytes;
        }

        @Override public String getName() { return name; }
        @Override public String getOriginalFilename() { return originalFilename; }
        @Override public String getContentType() { return contentType; }
        @Override public boolean isEmpty() { return bytes.length == 0; }
        @Override public long getSize() { return bytes.length; }
        @Override public byte[] getBytes() { return bytes.clone(); }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        @Override public void transferTo(File dest) throws IOException { Files.write(dest.toPath(), bytes); }
    }
}

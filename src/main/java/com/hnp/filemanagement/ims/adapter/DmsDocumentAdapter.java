package com.hnp.filemanagement.ims.adapter;

import com.hnp.filemanagement.file.domain.DownloadChannel;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileDownloadDTO;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.GeneratedContent;
import com.hnp.filemanagement.file.domain.UploadPolicyService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.file.web.DownloadAudit;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.ims.port.ImsContent;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.file.domain.FileNames;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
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
    private final UploadPolicyService uploadPolicyService;
    private final FileInfoRepository fileInfoRepository;
    private final FileDetailsRepository fileDetailsRepository;
    private final FolderService folderService;
    private final FolderRepository folderRepository;
    private final FolderAccessService folderAccessService;
    private final AppSettingService appSettingService;
    private final DownloadAudit downloadAudit;

    public DmsDocumentAdapter(ImsTrashPurgeGuard references,
                              FileService fileService,
                              UploadPolicyService uploadPolicyService,
                              FileInfoRepository fileInfoRepository,
                              FileDetailsRepository fileDetailsRepository,
                              FolderService folderService,
                              FolderRepository folderRepository,
                              FolderAccessService folderAccessService,
                              AppSettingService appSettingService,
                              DownloadAudit downloadAudit) {
        this.references = references;
        this.fileService = fileService;
        this.uploadPolicyService = uploadPolicyService;
        this.fileInfoRepository = fileInfoRepository;
        this.fileDetailsRepository = fileDetailsRepository;
        this.folderService = folderService;
        this.folderRepository = folderRepository;
        this.folderAccessService = folderAccessService;
        this.appSettingService = appSettingService;
        this.downloadAudit = downloadAudit;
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
        return accessibleRef(file, revision, labelOf(folderService.ancestryOf(file.getFolder())));
    }

    @Override
    public DocumentRef resolveForViewer(Integer fileInfoId, Integer fileDetailsId, int principalId) {
        FileKey key = new FileKey(fileInfoId, fileDetailsId);
        return resolveForViewer(List.of(key), principalId).get(key);
    }

    @Override
    public DocumentRef resolveControlledForViewer(Integer fileInfoId, Integer fileDetailsId, int principalId) {
        FileKey key = new FileKey(fileInfoId, fileDetailsId);
        return resolveControlledForViewer(List.of(key), principalId).get(key);
    }

    @Override
    public Map<FileKey, DocumentRef> resolveForViewer(Collection<FileKey> files, int principalId) {
        FolderAccess access = folderAccessService.accessFor(principalId);
        return resolve(files, file -> folderAccessService.allowsRead(access, file));
    }

    @Override
    public Map<FileKey, DocumentRef> resolveControlledForViewer(Collection<FileKey> files, int principalId) {
        String imsRoot = imsRootPath();
        FolderAccess access = folderAccessService.accessFor(principalId);
        return resolve(files, file -> isInside(imsRoot, file.getFolder()) || folderAccessService.allowsRead(access, file));
    }

    /**
     * What a viewer may be told of each file. A file they may not read, one in the bin and one that is gone are
     * answered by id alone: never a name, a folder or a version (the DOC-LINK rule).
     */
    private Map<FileKey, DocumentRef> resolve(Collection<FileKey> keys, Predicate<FileInfo> readable) {
        Map<Integer, FileDetails> revisions = fileDetailsRepository.findAllById(keys.stream()
                        .map(FileKey::fileDetailsId).filter(Objects::nonNull).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(FileDetails::getId, Function.identity()));
        Map<FileKey, Integer> fileIds = new HashMap<>();
        for (FileKey key : keys) {
            FileDetails revision = revisions.get(key.fileDetailsId());
            Integer fileId = key.fileInfoId() != null || revision == null || revision.getFileInfo() == null
                    ? key.fileInfoId() : revision.getFileInfo().getId();
            if (fileId != null) {
                fileIds.put(key, fileId);
            }
        }
        Map<Integer, FileInfo> files = new HashMap<>();
        if (!fileIds.isEmpty()) {
            fileInfoRepository.findByIdsWithFolderAndCreator(new HashSet<>(fileIds.values()))
                    .forEach(file -> files.put(file.getId(), file));
        }
        List<FileInfo> shown = files.values().stream().filter(file -> !inBin(file)).filter(readable).toList();
        Set<Integer> shownIds = shown.stream().map(FileInfo::getId).collect(Collectors.toSet());
        Map<Integer, String> places = placesOf(shown);

        Map<FileKey, DocumentRef> refs = new HashMap<>();
        for (FileKey key : keys) {
            Integer fileId = fileIds.get(key);
            FileInfo file = files.get(fileId);
            refs.put(key, shownIds.contains(fileId)
                    ? accessibleRef(file, revisions.get(key.fileDetailsId()), places.get(file.getFolder().getId()))
                    : new DocumentRef(fileId, key.fileDetailsId(), null, null, null, null,
                            file != null && inBin(file), false));
        }
        return refs;
    }

    private static boolean inBin(FileInfo file) {
        return file.getFolder().getPath().startsWith(BIN_PREFIX);
    }

    /** Each folder's names from the top, the ancestors of them all read together. */
    private Map<Integer, String> placesOf(Collection<FileInfo> files) {
        if (files.isEmpty()) {
            return Map.of();
        }
        Map<Integer, Folder> folders = new HashMap<>();
        files.forEach(file -> folders.put(file.getFolder().getId(), file.getFolder()));
        Map<Integer, String> places = new HashMap<>();
        folderService.ancestryOf(folders.values()).forEach((id, ancestry) -> places.put(id, labelOf(ancestry)));
        return places;
    }

    private static String labelOf(List<Folder> ancestry) {
        return ancestry.stream()
                .map(a -> a.getDisplayName() != null && !a.getDisplayName().isBlank() ? a.getDisplayName() : a.getName())
                .collect(Collectors.joining(" / "));
    }

    @Override
    public byte[] readControlledRevision(int fileDetailsId, int principalId, int maxBytes) {
        FileDetails details = requireRevisionWithFile(fileDetailsId);
        FileDownloadDTO download = openControlled(details, principalId);
        if (details.getFileSize() > maxBytes) {
            throw tooLargeToWorkOn(fileDetailsId, maxBytes);
        }
        try (InputStream in = download.getResource().getInputStream()) {
            byte[] bytes = in.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw tooLargeToWorkOn(fileDetailsId, maxBytes);
            }
            return bytes;
        } catch (IOException e) {
            throw new BusinessException("could not read stored revision bytes, id=" + fileDetailsId);
        }
    }

    private static InvalidDataException tooLargeToWorkOn(int fileDetailsId, int maxBytes) {
        return new InvalidDataException("revision id=" + fileDetailsId + " is larger than " + maxBytes + " bytes",
                "ims.document.error.wordTooLarge", UploadPolicyService.megabytesOf(maxBytes));
    }

    private FileDetails requireRevisionWithFile(int fileDetailsId) {
        return fileDetailsRepository.findByIdWithFileInfo(fileDetailsId)
                .orElseThrow(() -> new ResourceNotFoundException("file revision not found, id=" + fileDetailsId));
    }

    /** Below the IMS root the caller's IMS scope decided already; anywhere else the folder's own access does. */
    private FileDownloadDTO openControlled(FileDetails details, int principalId) {
        FileInfo file = details.getFileInfo();
        return file != null && isInsideImsRoot(file.getFolder())
                ? fileService.downloadViaShareLink(details.getId())
                : fileService.downloadFile(details.getId(), principalId);
    }

    @Override
    public DownloadedDocument downloadControlledRevision(int fileDetailsId, int principalId) {
        FileDownloadDTO download = openControlled(requireRevisionWithFile(fileDetailsId), principalId);
        downloadAudit.served(download, DownloadChannel.PAGE);
        return new DownloadedDocument(download.getFileName(),
                download.getContentType() != null ? download.getContentType() : "application/octet-stream",
                download.getResource());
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
        return storeOrAddVersion(folderId, fileNameWithExt, new GeneratedFile(fileNameWithExt, contentType, content),
                description, hiddenFromSearch, principalId);
    }

    @Override
    public void requireUploadSize(String fileName, long size) {
        uploadPolicyService.requireSize(fileName, size);
    }

    @Override
    @Transactional
    public StoredDocument storeUploadedFile(int folderId, String fileNameWithExt, String contentType,
                                            ImsContent content, String description, int principalId) {
        return storeOrAddVersion(folderId, fileNameWithExt, new ImsFile(fileNameWithExt, contentType, content),
                description, false, principalId);
    }

    private StoredDocument storeOrAddVersion(int folderId, String fileNameWithExt, MultipartFile multipart,
                                             String description, boolean hiddenFromSearch, int principalId) {
        String baseName = FileNames.withoutExtension(fileNameWithExt);
        Folder targetFolder = folderRepository.findById(folderId).orElse(null);
        requireManagedTarget(targetFolder);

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
            fileService.createNewFileDetailsManaged(upload, principalId);
            fileInfo.setSearchHidden(hiddenFromSearch);

            FileDetails newest = fileDetailsRepository.findByFileInfoIdIn(List.of(fileInfo.getId())).stream()
                    .max(Comparator.comparingInt(FileDetails::getVersion).thenComparingInt(FileDetails::getId))
                    .orElseThrow();
            return new StoredDocument(fileInfo.getId(), newest.getId(), newest.getFileName(), newest.getVersion());
        }

        return createFile(folderId, multipart, description, hiddenFromSearch, principalId);
    }

    @Override
    @Transactional
    public StoredDocument storeNewDraft(int folderId, String name, String contentType, ImsContent content,
                                        String description, int principalId) {
        requireManagedTarget(folderRepository.findById(folderId).orElse(null));
        return createFile(folderId, new ImsFile(name, contentType, content), description, true, principalId);
    }

    private StoredDocument createFile(int folderId, MultipartFile multipart, String description,
                                      boolean hiddenFromSearch, int principalId) {
        FileInfoDTO create = new FileInfoDTO();
        create.setFolderId(folderId);
        create.setDescription(description != null ? description : "");
        create.setMultipartFile(multipart);
        FileDetailsDTO created = fileService.createNewFileManaged(create, principalId, FileService.PRIVATE);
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
                .filter(FileInfo::isSearchHidden)
                .filter(file -> file.getFileDetailsList().size() == 1
                        && file.getFileDetailsList().getFirst().getId().equals(fileDetailsId))
                .filter(file -> isInsideImsRoot(file.getFolder()))
                .filter(file -> references.reasonFileCannotBePurged(file.getId()).isEmpty()
                        && references.reasonRevisionCannotBePurged(fileDetailsId).isEmpty())
                .ifPresent(file -> fileService.deleteCompleteFileByIdManaged(file.getId(), principalId));
    }

    @Override
    public List<DocumentRef> listReadableFiles(String query, int principalId, int limit) {
        int bounded = Math.max(1, Math.min(limit, 100));
        var page = fileService.getPageFileInfo(bounded, 0, query == null ? "" : query, principalId).content();
        if (page.isEmpty()) return List.of();
        var ids = page.stream().map(FileInfoDTO::getId).toList();
        var latest = fileDetailsRepository.findLatestVersionOf(ids).stream()
                .collect(Collectors.toMap(fd -> fd.getFileInfo().getId(), fd -> fd, (a, b) -> a));
        return page.stream().filter(f -> latest.containsKey(f.getId())).map(f -> {
            FileDetails revision = latest.get(f.getId());
            return new DocumentRef(f.getId(), revision.getId(), revision.getFileName(), revision.getVersion(),
                    revision.getFileExtension(), f.getFolderTitle(), false, true);
        }).toList();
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
        return Optional.of(labelOf(folderService.ancestryOf(folder)));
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
            currentId = folderService.createManagedSubfolder(currentId, clean, clean, principalId).id();
        }
        return Optional.of(currentId);
    }

    private void requireManagedTarget(Folder folder) {
        if (!isInsideImsRoot(folder)) {
            throw new InvalidDataException("outside managed IMS storage", "ims.error.imsRootFolderNotConfigured");
        }
    }

    private boolean isInsideImsRoot(Folder folder) {
        return isInside(imsRootPath(), folder);
    }

    /** The path everything the IMS stores is under; null while no folder is chosen for it. */
    private String imsRootPath() {
        return appSettingService.getImsRootFolderId().flatMap(folderRepository::findById).map(Folder::getPath).orElse(null);
    }

    private static boolean isInside(String root, Folder folder) {
        return root != null && folder != null && folder.getPath() != null && folder.getPath().startsWith(root);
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

    private static DocumentRef accessibleRef(FileInfo file, FileDetails revision, String folderPath) {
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

    /** A file of the IMS as the upload path takes one: read from its source as it is stored, never held here. */
    private static class ImsFile implements MultipartFile {
        private final String fileName;
        private final String contentType;
        private final ImsContent content;

        private ImsFile(String fileName, String contentType, ImsContent content) {
            this.fileName = fileName;
            this.contentType = contentType;
            this.content = content;
        }

        @Override public String getName() { return "multipartFile"; }
        @Override public String getOriginalFilename() { return fileName; }
        @Override public String getContentType() { return contentType; }
        @Override public boolean isEmpty() { return content.size() == 0; }
        @Override public long getSize() { return content.size(); }
        @Override public InputStream getInputStream() throws IOException { return content.open(); }

        /** Part of the interface, and not used by the upload path. */
        @Override public byte[] getBytes() throws IOException {
            try (InputStream in = content.open()) {
                return in.readAllBytes();
            }
        }

        @Override public void transferTo(File dest) throws IOException {
            try (InputStream in = content.open()) {
                Files.copy(in, dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    /** A file the IMS made itself. */
    private static final class GeneratedFile extends ImsFile implements GeneratedContent {
        private GeneratedFile(String fileName, String contentType, byte[] bytes) {
            super(fileName, contentType, ImsContent.of(bytes));
        }
    }
}

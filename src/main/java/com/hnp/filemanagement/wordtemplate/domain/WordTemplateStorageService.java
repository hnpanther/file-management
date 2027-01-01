package com.hnp.filemanagement.wordtemplate.domain;

import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort;
import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileDownloadDTO;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileNames;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.file.domain.GeneratedContent;
import com.hnp.filemanagement.file.domain.UploadPolicyService;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderKind;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.shared.util.SearchTerms;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Storage bridge for the standalone Word Templates module (roadmap 8.27 steps 1 &amp; 2).
 *
 * <p>Enforces the strict separation between:
 * <ol>
 *   <li><b>Raw {@code .docx} templates:</b> stored inside the dedicated, explorer-read-only root
 *       folder configured under {@code word-template.root-folder-id}.</li>
 *   <li><b>Generated user documents:</b> written into the real working DMS folder chosen by the
 *       user (or configured as the template's default target folder) through normal
 *       {@link FileService#createNewFile} / {@link FileService#createNewFileDetails}, so regular
 *       folder {@code WRITE} grants, folder class container rules, file check-out locks, metadata,
 *       and quotas apply without bypass.</li>
 * </ol>
 */
@Service
@Transactional(readOnly = true)
public class WordTemplateStorageService {

    private static final String BIN_PREFIX = "/0/";

    public record FolderOption(int id, String label) {}

    private final AppSettingService appSettingService;
    private final FolderRepository folderRepository;
    private final FolderService folderService;
    private final FolderAccessService folderAccessService;
    private final FileService fileService;
    private final FileInfoRepository fileInfoRepository;
    private final FileDetailsRepository fileDetailsRepository;
    private final NamedParameterJdbcTemplate jdbc;

    public WordTemplateStorageService(AppSettingService appSettingService,
                                      FolderRepository folderRepository,
                                      FolderService folderService,
                                      FolderAccessService folderAccessService,
                                      FileService fileService,
                                      FileInfoRepository fileInfoRepository,
                                      FileDetailsRepository fileDetailsRepository,
                                      NamedParameterJdbcTemplate jdbc) {
        this.appSettingService = appSettingService;
        this.folderRepository = folderRepository;
        this.folderService = folderService;
        this.folderAccessService = folderAccessService;
        this.fileService = fileService;
        this.fileInfoRepository = fileInfoRepository;
        this.fileDetailsRepository = fileDetailsRepository;
        this.jdbc = jdbc;
    }

    public Optional<Integer> configuredWordTemplateRootFolderId() {
        return appSettingService.getWordTemplateRootFolderId();
    }

    public int requireWordTemplateRootFolderId() {
        return appSettingService.getWordTemplateRootFolderId()
                .orElseThrow(() -> new InvalidDataException(
                        "Word Templates root folder is not configured in General Settings",
                        "wordTemplate.error.rootFolderNotConfigured"));
    }

    /**
     * Stores an uploaded raw {@code .docx} template inside the dedicated Word Templates root folder
     * ({@code Home / WordTemplates / <templateKey> / <fileName>}).
     */
    @Transactional
    public DocControlDocumentPort.StoredDocument storeRawTemplateDocx(
            String templateKey, String fileNameWithExt, DocControlContent content,
            String description, int principalId) {
        int rootId = requireWordTemplateRootFolderId();
        String folderSegment = sanitizeSegment(templateKey);
        int targetFolderId = ensureManagedSubfolder(rootId, folderSegment, principalId);
        MultipartFile multipart = new ContentMultipartFile(fileNameWithExt, DocxTemplateEngine.DOCX_CONTENT_TYPE, content);

        String baseName = FileNames.withoutExtension(fileNameWithExt);
        Optional<FileInfo> existing = fileService.holdNamed(targetFolderId, baseName)
                .filter(f -> f.getFileName().equalsIgnoreCase(baseName));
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
            FileDetails newest = fileDetailsRepository.findByFileInfoIdIn(List.of(fileInfo.getId())).stream()
                    .max(Comparator.comparingInt(FileDetails::getVersion).thenComparingInt(FileDetails::getId))
                    .orElseThrow();
            return new DocControlDocumentPort.StoredDocument(
                    fileInfo.getId(), newest.getId(), newest.getFileName(), newest.getVersion());
        }

        FileInfoDTO create = new FileInfoDTO();
        create.setFolderId(targetFolderId);
        create.setDescription(description != null ? description : "");
        create.setMultipartFile(multipart);
        FileDetailsDTO created = fileService.createNewFileManaged(create, principalId, FileService.PRIVATE);
        return new DocControlDocumentPort.StoredDocument(
                created.getFileInfoId(), created.getId(), created.getFileName(), created.getVersion());
    }

    /**
     * Reads raw {@code .docx} template bytes. Templates living under the dedicated Word Templates
     * root (or legacy Document Control root) are readable by any authorized template user without
     * needing direct DMS grants on the protected template folder.
     */
    public byte[] readRawTemplateBytes(int fileDetailsId, int principalId, int maxBytes) {
        FileDetails details = fileDetailsRepository.findByIdWithFileInfo(fileDetailsId)
                .orElseThrow(() -> new ResourceNotFoundException("file revision not found, id=" + fileDetailsId));
        FileInfo file = details.getFileInfo();
        boolean insideProtectedRoot = file != null && (isInsideSettingRoot(file.getFolder(), appSettingService.getWordTemplateRootFolderId())
                || isInsideSettingRoot(file.getFolder(), appSettingService.getDocControlRootFolderId()));
        FileDownloadDTO download = insideProtectedRoot
                ? fileService.downloadViaShareLink(details.getId())
                : fileService.downloadFile(details.getId(), principalId);
        if (details.getFileSize() > maxBytes) {
            throw new InvalidDataException("revision id=" + fileDetailsId + " exceeds " + maxBytes + " bytes",
                    "docControl.document.error.wordTooLarge", UploadPolicyService.megabytesOf(maxBytes));
        }
        try (InputStream in = download.getResource().getInputStream()) {
            byte[] bytes = in.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new InvalidDataException("revision id=" + fileDetailsId + " exceeds " + maxBytes + " bytes",
                        "docControl.document.error.wordTooLarge", UploadPolicyService.megabytesOf(maxBytes));
            }
            return bytes;
        } catch (IOException e) {
            throw new BusinessException("could not read template bytes, id=" + fileDetailsId);
        }
    }

    /**
     * Stores a generated {@code .docx} into a real user working DMS folder using normal user write
     * rules (never bypassing folder grants, folder class rules, check-out locks, or quotas).
     */
    @Transactional
    public DocControlDocumentPort.StoredDocument storeGeneratedOutput(
            int targetFolderId, String fileNameWithExt, byte[] docxBytes,
            String description, String outputMode, int principalId) {
        Folder folder = folderAccessService.requireFolder(targetFolderId);
        FolderAccess access = folderAccessService.accessFor(principalId);
        folderAccessService.requireWriteAccess(access, folder);
        if (!FolderService.acceptsFiles(folder)) {
            throw new InvalidDataException("target folder cannot hold files, id=" + targetFolderId,
                    "wordTemplate.error.invalidTargetFolder");
        }

        MultipartFile multipart = new GeneratedDocxFile(fileNameWithExt, docxBytes);
        String baseName = FileNames.withoutExtension(fileNameWithExt);

        if ("NEW_OR_VERSION".equalsIgnoreCase(outputMode)) {
            Optional<FileInfo> existing = fileService.holdNamed(targetFolderId, baseName)
                    .filter(f -> f.getFileName().equalsIgnoreCase(baseName));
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
                fileService.createNewFileDetails(upload, principalId);
                FileDetails newest = fileDetailsRepository.findByFileInfoIdIn(List.of(fileInfo.getId())).stream()
                        .max(Comparator.comparingInt(FileDetails::getVersion).thenComparingInt(FileDetails::getId))
                        .orElseThrow();
                return new DocControlDocumentPort.StoredDocument(
                        fileInfo.getId(), newest.getId(), newest.getFileName(), newest.getVersion());
            }
        }

        FileInfoDTO create = new FileInfoDTO();
        create.setFolderId(targetFolderId);
        create.setDescription(description != null ? description : "");
        create.setMultipartFile(multipart);
        FileDetailsDTO created = fileService.createNewFile(create, principalId, FileService.PRIVATE);
        return new DocControlDocumentPort.StoredDocument(
                created.getFileInfoId(), created.getId(), created.getFileName(), created.getVersion());
    }

    /** Resolves a folder's readable breadcrumb label if it exists outside the recycle bin and is writable. */
    public Optional<FolderOption> writableFolderOption(int folderId, int principalId) {
        Folder folder = folderRepository.findById(folderId).orElse(null);
        if (folder == null || folder.getPath() == null || folder.getPath().startsWith(BIN_PREFIX)) {
            return Optional.empty();
        }
        FolderAccess access = folderAccessService.accessFor(principalId);
        if (!FolderService.acceptsFiles(folder) || !folderAccessService.allowsWrite(access, folder)) {
            return Optional.empty();
        }
        return Optional.of(new FolderOption(folder.getId(), breadcrumbLabel(folder)));
    }

    /** Resolves a folder's breadcrumb label if readable (for displaying default target folders). */
    public Optional<String> folderLabelIfReadable(int folderId, int principalId) {
        Folder folder = folderRepository.findById(folderId).orElse(null);
        if (folder == null || folder.getPath() == null || folder.getPath().startsWith(BIN_PREFIX)) {
            return Optional.empty();
        }
        if (!folderAccessService.accessFor(principalId).canRead(folder.getPath())) {
            return Optional.empty();
        }
        return Optional.of(breadcrumbLabel(folder));
    }

    /**
     * Lists writable working folders matching {@code query} (outside recycle bin, outside
     * protected module root folders, and excluding container-only classes) directly in SQL with
     * batched ancestry resolution — O(1) queries regardless of tree size.
     */
    public List<FolderOption> searchWritableFolders(String query, int principalId, int limit) {
        int capped = Math.max(1, Math.min(limit, 200));
        FolderAccess access = folderAccessService.accessFor(principalId);
        if (!access.unrestricted() && access.writablePaths().isEmpty()) {
            return List.of();
        }
        String rootPath = folderService.root().getPath();
        String dcRootPath = rootPathFor(appSettingService.getDocControlRootFolderId());
        String wtRootPath = rootPathFor(appSettingService.getWordTemplateRootFolderId());
        String term = query == null ? "" : SearchKey.forSearch(query.trim());

        StringBuilder sql = new StringBuilder("""
                SELECT f.id
                FROM folder f
                LEFT JOIN folder_class fc ON fc.id = f.class_id
                WHERE f.kind NOT IN ('ROOT', 'PROFILES')
                  AND f.path NOT LIKE '/0/%'
                  AND f.path LIKE :rootPath || '%'
                  AND COALESCE(fc.container_only, FALSE) = FALSE
                """);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("rootPath", rootPath)
                .addValue("limit", capped);
        if (dcRootPath != null) {
            sql.append("  AND f.path NOT LIKE :dcRoot || '%'\n");
            params.addValue("dcRoot", dcRootPath);
        }
        if (wtRootPath != null) {
            sql.append("  AND f.path NOT LIKE :wtRoot || '%'\n");
            params.addValue("wtRoot", wtRootPath);
        }
        if (!access.unrestricted()) {
            sql.append("  AND EXISTS (SELECT 1 FROM unnest(CAST(:writablePrefixes AS text[])) p WHERE f.path LIKE p || '%')\n");
            params.addValue("writablePrefixes", access.writablePaths().toArray(String[]::new));
        }
        if (!term.isEmpty()) {
            sql.append("""
                      AND (replace(f.search_name, ' ', '') LIKE :pattern ESCAPE '\\'
                           OR replace(f.search_display_name, ' ', '') LIKE :pattern ESCAPE '\\')
                    """);
            params.addValue("pattern", "%" + SearchTerms.escapeLike(term) + "%");
        }
        sql.append("ORDER BY f.depth ASC, UPPER(f.name) ASC, f.id ASC LIMIT :limit");

        List<Integer> ids = jdbc.queryForList(sql.toString(), params, Integer.class);
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<Integer, Folder> byId = folderRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Folder::getId, Function.identity()));
        List<Folder> ordered = ids.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
        Map<Integer, List<Folder>> ancestries = folderService.ancestryOf(ordered);
        return ordered.stream()
                .map(f -> new FolderOption(f.getId(), formatAncestry(ancestries.getOrDefault(f.getId(), List.of(f)))))
                .toList();
    }

    private String rootPathFor(Optional<Integer> rootId) {
        return rootId.flatMap(folderRepository::findById).map(Folder::getPath).orElse(null);
    }

    private static String formatAncestry(List<Folder> ancestry) {
        return ancestry.stream()
                .map(a -> a.getDisplayName() != null && !a.getDisplayName().isBlank() ? a.getDisplayName() : a.getName())
                .collect(Collectors.joining(" / "));
    }

    /** Validates that a folder id is a valid writable working folder (never a protected module root). */
    public void requireValidTargetFolder(int folderId, int principalId) {
        Folder folder = folderAccessService.requireFolder(folderId);
        FolderAccess access = folderAccessService.accessFor(principalId);
        folderAccessService.requireWriteAccess(access, folder);
        if (!FolderService.acceptsFiles(folder)) {
            throw new InvalidDataException("target folder cannot hold files, id=" + folderId,
                    "wordTemplate.error.invalidTargetFolder");
        }
    }

    private int ensureManagedSubfolder(int parentId, String segment, int principalId) {
        if (segment == null || segment.isBlank()) {
            return parentId;
        }
        return folderRepository.findByParentIdAndNameIgnoreCase(parentId, segment)
                .map(Folder::getId)
                .orElseGet(() -> folderService.createManagedSubfolder(parentId, segment, segment, principalId).id());
    }

    private boolean isInsideSettingRoot(Folder folder, Optional<Integer> rootId) {
        if (folder == null || folder.getPath() == null || rootId.isEmpty()) {
            return false;
        }
        return folderRepository.findById(rootId.get())
                .map(Folder::getPath)
                .filter(path -> folder.getPath().startsWith(path))
                .isPresent();
    }

    private String breadcrumbLabel(Folder folder) {
        return folderService.ancestryOf(folder).stream()
                .map(a -> a.getDisplayName() != null && !a.getDisplayName().isBlank() ? a.getDisplayName() : a.getName())
                .collect(Collectors.joining(" / "));
    }

    private static String sanitizeSegment(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().replaceAll("[\\\\/:*?\"<>|]", "-");
        while (s.endsWith(".") || s.endsWith(" ")) {
            s = s.substring(0, s.length() - 1);
        }
        if (s.equals(".") || s.equals("..")) {
            return "";
        }
        return s.length() > 120 ? s.substring(0, 120).trim() : s;
    }

    private static class ContentMultipartFile implements MultipartFile {
        private final String fileName;
        private final String contentType;
        private final DocControlContent content;

        private ContentMultipartFile(String fileName, String contentType, DocControlContent content) {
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

    private static final class GeneratedDocxFile extends ContentMultipartFile implements GeneratedContent {
        private GeneratedDocxFile(String fileName, byte[] bytes) {
            super(fileName, DocxTemplateEngine.DOCX_CONTENT_TYPE, DocControlContent.of(bytes));
        }
    }
}

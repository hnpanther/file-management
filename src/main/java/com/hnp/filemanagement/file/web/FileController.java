package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.form.MetadataForm;
import com.hnp.filemanagement.form.MetadataForms;
import com.hnp.filemanagement.form.web.MetadataFormView;
import com.hnp.filemanagement.file.domain.FileMetadataService;
import com.hnp.filemanagement.shared.metadata.MetadataView;
import java.util.List;
import java.util.Optional;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.shared.exception.PublishNotAllowedException;
import com.hnp.filemanagement.retention.LegalHolds;
import com.hnp.filemanagement.retention.RetentionProtection;
import com.hnp.filemanagement.file.domain.FileOrder;
import com.hnp.filemanagement.content.ContentExtractionService;
import com.hnp.filemanagement.file.domain.FileDownloadService;
import com.hnp.filemanagement.file.domain.DownloadChannel;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileDownloadDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileLockService;
import com.hnp.filemanagement.file.domain.FileLockedException;
import com.hnp.filemanagement.file.domain.FileUploadDTO;
import com.hnp.filemanagement.file.domain.PublicFileDetailsDTO;
import com.hnp.filemanagement.shared.web.PageResponse;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.folder.domain.QuotaExceededException;
import com.hnp.filemanagement.file.domain.FileHistoryService;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.file.domain.UploadPolicyService;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.PageRequests;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.file.domain.FileNames;
import com.hnp.filemanagement.shared.validation.InsertValidation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.hnp.filemanagement.shared.config.FileManagementProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;


/**
 * The file pages: upload, the paged list, one file with its versions, the public list, and the two
 * download endpoints.
 *
 * <p>Two downloads exist on purpose. {@code public-download/{id}} serves a file whose own state and
 * whose parent's state are both active, and is reachable without signing in; the other requires a
 * permission and serves any version. They must not be merged - the first is the anonymous path.
 *
 * <p>Uploading a file that already exists is not an error: depending on what matches, the service
 * stores a new format of the current version or a new version. The page cannot tell the two apart
 * and does not need to.
 */
@Controller
@RequestMapping("/files")
public class FileController {

    private static final Logger logger = LoggerFactory.getLogger(FileController.class);

    private final GlobalGeneralLogging globalGeneralLogging;
    private final FileService fileService;
    private final FileDownloadService fileDownloadService;
    private final DownloadAudit downloadAudit;
    private final UploadPolicyService uploadPolicyService;
    private final UiMessages messages;
    private final FileHistoryService fileHistoryService;
    private final ContentExtractionService contentExtractionService;
    private final FileLockService fileLockService;
    private final com.hnp.filemanagement.file.domain.FileExcelExportService fileExcelExportService;
    private final com.hnp.filemanagement.webhook.FolderWebhookService folderWebhookService;
    private final RetentionProtection retentionProtection;
    private final LegalHolds legalHolds;
    private final MetadataForms metadataForms;
    private final MetadataFormView metadataFormView;
    private final MetadataView metadataView;
    private final FileMetadataService fileMetadataService;
    private final com.hnp.filemanagement.wordtemplate.domain.WordTemplateProvenanceService wordTemplateProvenanceService;

    private final int defaultPageSize;

    public FileController(GlobalGeneralLogging globalGeneralLogging, FileService fileService,
                          MetadataForms metadataForms, MetadataFormView metadataFormView, MetadataView metadataView,
                          FileMetadataService fileMetadataService,
                          UploadPolicyService uploadPolicyService, FileManagementProperties properties,
                          UiMessages messages, FileHistoryService fileHistoryService,
                          FileDownloadService fileDownloadService, DownloadAudit downloadAudit,
                          ContentExtractionService contentExtractionService,
                          FileLockService fileLockService,
                          com.hnp.filemanagement.file.domain.FileExcelExportService fileExcelExportService,
                          com.hnp.filemanagement.webhook.FolderWebhookService folderWebhookService,
                          RetentionProtection retentionProtection, LegalHolds legalHolds,
                          com.hnp.filemanagement.wordtemplate.domain.WordTemplateProvenanceService wordTemplateProvenanceService) {
        this.retentionProtection = retentionProtection;
        this.legalHolds = legalHolds;
        this.metadataForms = metadataForms;
        this.metadataFormView = metadataFormView;
        this.metadataView = metadataView;
        this.fileMetadataService = fileMetadataService;
        this.wordTemplateProvenanceService = wordTemplateProvenanceService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.fileService = fileService;
        this.uploadPolicyService = uploadPolicyService;
        this.defaultPageSize = properties.defaults().pageSize();
        this.messages = messages;
        this.fileHistoryService = fileHistoryService;
        this.fileDownloadService = fileDownloadService;
        this.downloadAudit = downloadAudit;
        this.contentExtractionService = contentExtractionService;
        this.fileLockService = fileLockService;
        this.fileExcelExportService = fileExcelExportService;
        this.folderWebhookService = folderWebhookService;
    }

    @PreAuthorize("hasAuthority('GET_ALL_FILE_INFO_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("file-info/export.xlsx")
    public ResponseEntity<byte[]> exportFilesExcel(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                                   @RequestParam(name = "search", required = false) String search) {
        globalGeneralLogging.detail("export files excel" + (search == null || search.isBlank() ? "" : " (filtered)"));
        return com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder.toResponse(
                fileExcelExportService.exportFileList(search, userDetails.getId()),
                "files.xlsx");
    }

    /** Whether this person holds the permission, ADMIN counting as every permission. */
    private static boolean holds(UserDetailsImpl userDetails, String permission) {
        return userDetails.getAuthorities().stream().map(org.springframework.security.core.GrantedAuthority::getAuthority)
                .anyMatch(authority -> authority.equals(permission) || authority.equals("ADMIN"));
    }

    /**
     * What this person may upload, for the form's hint and the file picker's {@code accept}:
     * extension → megabytes, and the same as one {@code .pdf,.png} string.
     */
    private void addUploadLimits(Model model, int principalId) {
        java.util.Map<String, Long> limitsMb = new java.util.LinkedHashMap<>();
        uploadPolicyService.effectiveLimitsFor(principalId)
                .forEach((extension, bytes) -> limitsMb.put(extension, UploadPolicyService.megabytesOf(bytes)));
        model.addAttribute("uploadLimits", limitsMb);
        model.addAttribute("uploadAccept", limitsMb.keySet().stream().map(e -> "." + e)
                .collect(java.util.stream.Collectors.joining(",")));
    }

    /** A quota refusal in the page's language, with the numbers it carries (roadmap 10.4). */
    private String quotaExceededMessage(QuotaExceededException e) {
        return messages.get("upload.refused.quota", e.getFolderName(),
                UploadPolicyService.megabytesOf(e.getQuotaBytes()),
                UploadPolicyService.megabytesOf(e.getUsedBytes()),
                UploadPolicyService.megabytesOf(e.getIncomingBytes()));
    }

    /** One debug line per upload, safe when the request carried no file part at all. */
    private void logUpload(MultipartFile file) {
        logger.debug("upload originalName={}, contentType={}, size={}",
                file == null ? null : file.getOriginalFilename(),
                file == null ? null : file.getContentType(),
                file == null ? 0 : file.getSize());
    }

    /**
     * What a refused upload says to the person who sent it: the refusal's own message when it has one ({@link InvalidDataException#getMessageCode()}), and the generic
     * sentence only for what a person could not have caused - a hidden field that does not add up.
     */
    private String reasonOf(InvalidDataException e) {
        return e.getMessageCode()
                .map(code -> messages.get(code, e.getMessageArguments()))
                .orElseGet(() -> messages.get("form.invalid"));
    }

    /**
     * A form that did not bind, said by field. What is left to fail at binding on the two upload
     * forms is a missing value - the file's kind and content are judged by the service, where the
     * answer can say which kinds this person may upload. A hidden field that is missing is not
     * something the person can fix, and gets the generic sentence.
     */
    private String bindingMessage(BindingResult bindingResult) {
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (String field : bindingResult.getFieldErrors().stream().map(FieldError::getField).distinct().toList()) {
            String label = switch (field) {
                case "multipartFile" -> messages.get("field.chooseFile");
                case "description", "fileDetailsDescription" -> messages.get("field.description");
                case "fileName" -> messages.get("field.fileTitle");
                case "version" -> messages.get("field.version");
                default -> null;
            };
            if (label == null) {
                return messages.get("form.invalid");
            }
            labels.add(label);
        }
        return labels.isEmpty() ? messages.get("form.invalid") : messages.get("form.fill", String.join(messages.get("form.listSeparator"), labels));
    }

    /**
     * The upload form. With {@code ?folderId=} - the link the explorer offers on a folder the
     * person may write into - the target is fixed to that folder and shown as a path (roadmap
     * 7.2 step 5). Without it, the form opens its folder chooser at the root, which reads
     * {@code /resource/folders/children} as the person drills down - the same endpoint the
     * explorer reads.
     *
     * <p>A {@code folderId} that cannot be filed into - the root, or outside the person's write
     * grants - falls back to the plain form with a message rather than an error page: the
     * person came here to upload, and the form is where they can still do that.
     */
    //CREATE_FILE_PAGE
    @PreAuthorize("hasAuthority('CREATE_FILE_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("create")
    public String getCreateFilePage(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                    @RequestParam(value = "folderId", required = false) Integer folderId,
                                    Model model) {

        int principalId = userDetails.getId();
        globalGeneralLogging.detail("create file page, folderId=" + folderId);

        FileInfoDTO fileInfoDTO = new FileInfoDTO();
        boolean showMessage = false;
        String message = "";

        if (folderId != null) {
            try {
                fileInfoDTO = fileService.uploadTargetOf(folderId, principalId);
            } catch (InvalidDataException | AccessDeniedException e) {
                globalGeneralLogging.detail(e.getClass().getSimpleName() + ":" + e.getMessage());
                showMessage = true;
                message = messages.get("file.upload.targetUnavailable");
            }
        }

        model.addAttribute("file", fileInfoDTO);
        model.addAttribute("pageType", "create");
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", false);
        model.addAttribute("message", message);
        addUploadLimits(model, principalId);

        return "file-management/files/save-file.html";
    }

    //SAVE_NEW_FILE
    @PreAuthorize("hasAuthority('SAVE_NEW_FILE') || hasAuthority('ADMIN')")
    @PostMapping
    public String saveNewFile(@AuthenticationPrincipal UserDetailsImpl userDetails, @ModelAttribute @Validated(InsertValidation.class) FileInfoDTO fileInfoDTO,
                              BindingResult bindingResult,
                              // The form's "public" box: ticked sends 1, left alone sends nothing -
                              // private, as every upload is unless it asks (FileService.visibilityOf).
                              @RequestParam(value = "public-file", required = false) String publicFile,
                              Model model) {

        int principalId = userDetails.getId();
        globalGeneralLogging.detail("save new file name=" + fileInfoDTO.getFileName() + ", folderId=" + fileInfoDTO.getFolderId());
        logUpload(fileInfoDTO.getMultipartFile());

        boolean showMessage = true;
        boolean valid = false;
        String message = "";
        // The file just stored, for the success message's links to its page and its place in the explorer.
        Integer savedFileId = null;

        if(bindingResult.hasErrors()) {
            message = bindingMessage(bindingResult);
            globalGeneralLogging.invalid(bindingResult);
        } else {

            try {
                int visibility = FileService.visibilityOf(publicFile);
                // The permission a file is made public with on its page (issue 152); the form has no box without it.
                if (visibility == FileService.PUBLIC && !userDetails.holds(PermissionEnum.REST_CHANGE_FILE_INFO_STATE)) {
                    throw new PublishNotAllowedException("may upload but not publish, user id=" + principalId);
                }
                FileDetailsDTO fileDetailsDTO = fileService.createNewFile(fileInfoDTO, principalId, visibility);
                valid = true;
                savedFileId = fileDetailsDTO.getFileInfoId();
                message = messages.get("form.saved");
            } catch (QuotaExceededException e) {
                globalGeneralLogging.detail("QuotaExceededException:" + e.getMessage());
                message = quotaExceededMessage(e);
            } catch (InvalidDataException e) {
                globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
                message = reasonOf(e);
            } catch (PublishNotAllowedException e) {
                globalGeneralLogging.detail("PublishNotAllowedException:" + e.getMessage());
                message = messages.get("file.upload.publicNotAllowed");
            } catch (DuplicateResourceException e) {
                globalGeneralLogging.detail("DuplicateResourceException:" + e.getMessage());
                message = messages.get("file.duplicate");
            }

        }

        // In folder mode the form re-renders with the target still fixed, so its labels are
        // resolved again; a folder that no longer resolves simply drops the form back to the selects.
        if (fileInfoDTO.getFolderId() != null) {
            try {
                FileInfoDTO target = fileService.uploadTargetOf(fileInfoDTO.getFolderId(), principalId);
                fileInfoDTO.setFolderPath(target.getFolderPath());
                fileInfoDTO.setFolderTitle(target.getFolderTitle());
            } catch (InvalidDataException | AccessDeniedException e) {
                fileInfoDTO.setFolderId(null);
            }
        }

        model.addAttribute("file", fileInfoDTO);
        model.addAttribute("pageType", "create");
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);
        model.addAttribute("savedFileId", savedFileId);
        // A refused upload re-renders the form as it was sent, the box included.
        model.addAttribute("publicFile", FileService.visibilityOf(publicFile) == FileService.PUBLIC);
        addUploadLimits(model, principalId);

        return "file-management/files/save-file.html";
    }


    /**
     * The public file list. No permission: who may see it - everyone, or every signed-in person -
     * is the administrator's switch on {@code /settings/general}, which {@code SecurityConfig}
     * asks through {@code PublicFilesAuthorizationManager}.
     */
    @GetMapping("public-files")
    public String getAllPublicFile(Model model,
                                   @RequestParam(name = "page-size", required = false) Integer pageSize,
                                   @RequestParam(name = "page-number", required = false) Integer pageNumber,
                                   @RequestParam(name = "search", required = false) String search) {

        globalGeneralLogging.detail("all public files, pageSize=" + pageSize + ",pageNumber=" + pageNumber
                + (search == null || search.isBlank() ? "" : ", filtered=true"));

        pageSize = PageRequests.size(pageSize, defaultPageSize);
        pageNumber = PageRequests.number(pageNumber);

        PageResponse<PublicFileDetailsDTO> files = fileService.getPagePublicFiles(pageSize, pageNumber, search);

        model.addAttribute("files", files.content());
        model.addAttribute("pageSize", pageSize);
        model.addAttribute("pageNumber", pageNumber + 1);
        model.addAttribute("totalPages", files.totalPages());
        model.addAttribute("search", search);

        return "file-management/files/files-public.html";
    }

    //FILE_INFO_PAGE
    @PreAuthorize("hasAuthority('FILE_INFO_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("file-info/{id}")
    public String getFileInfoPage(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                  @PathVariable("id") int fileInfoId,
                                  @RequestParam(value = "revPage", required = false) Integer revPage,
                                  Model model) {

        int principalId = userDetails.getId();
        globalGeneralLogging.detail("fileInfo Page with id=" + fileInfoId + (revPage == null ? "" : " revPage=" + revPage));

        FileService.FileRevisionsPage page = fileService.getFileInfoPage(fileInfoId, PageRequests.number(revPage), principalId);
        FileInfoDTO fileInfoDTO = page.file();
        model.addAttribute("file", fileInfoDTO);
        model.addAttribute("lock", page.lock());
        // Given by itself, out of a folder the reader does not read: what there is to read, and nothing to do (roadmap 13.25).
        model.addAttribute("openedOnly", page.openedOnly());
        model.addAttribute("wordTemplateProvenance", wordTemplateProvenanceService.ofFile(fileInfoId).orElse(null));
        model.addAttribute("seesAccess", holds(userDetails, "ACCESS_REPORT_PAGE")
                || page.writable() && holds(userDetails, "WHO_HAS_ACCESS"));
        model.addAttribute("lockRules", fileLockService.rules());
        model.addAttribute("currentRevision", page.currentRevision());
        model.addAttribute("revisionsPage", page.revisions());
        model.addAttribute("totalRevisions", page.revisions().totalElements());
        // S3 bucket and key prefix beside external id (roadmap 13.27): shown under the same permission.
        if (holds(userDetails, "VIEW_FILE_EXTERNAL_ID")) {
            model.addAttribute("s3Location", page.s3Location());
        }
        // The file's metadata is its newest revision's (roadmap 12.2) - always the current revision, whatever page is open.
        model.addAttribute("currentMetadata", page.currentRevision() == null ? null : page.currentRevision().getMetadata());
        Optional<MetadataForm> form = metadataForms.ofFilesIn(fileInfoDTO.getFolderId());
        model.addAttribute("metadataForm", form.orElse(null));
        model.addAttribute("metadataDefects", form.isEmpty() || page.currentRevision() == null ? List.of()
                : metadataFormView.defects(form.get(), page.currentRevision().getMetadata()));
        // The file's own history, for whoever may read the history at all - asked only then.
        if (!page.openedOnly() && holds(userDetails, "FILE_HISTORY_PAGE")) {
            model.addAttribute("history", fileHistoryService.ofFile(fileInfoDTO.getExternalId()));
        }
        // And who downloaded it (2.7.0), likewise only for whoever may read the downloads.
        if (!page.openedOnly() && holds(userDetails, "FILE_DOWNLOADS_PAGE")) {
            model.addAttribute("downloads", fileDownloadService.ofFile(fileInfoId, principalId));
        }
        // How each shown revision's contents were read (2.16.0) - for whoever looks after the reading, as the
        // status page is; one statement for the page's revisions, asked only then.
        if (!page.openedOnly() && holds(userDetails, "CONTENT_EXTRACTION_PAGE")) {
            java.util.LinkedHashSet<Integer> shownIds = new java.util.LinkedHashSet<>();
            if (page.currentRevision() != null) {
                shownIds.add(page.currentRevision().getId());
            }
            fileInfoDTO.getFileDetailsDTOS().forEach(fd -> shownIds.add(fd.getId()));
            model.addAttribute("readings", contentExtractionService.readingsOf(java.util.List.copyOf(shownIds)));
            model.addAttribute("contentSearchEnabled", contentExtractionService.searchEnabled());
        }
        // Why it cannot be deleted, if it cannot (roadmap 13.5); and the holds it may be put under, for whoever may.
        model.addAttribute("retention", retentionProtection.ofFile(fileInfoId));
        if (!page.openedOnly() && holds(userDetails, "MANAGE_LEGAL_HOLDS")) {
            model.addAttribute("standingHolds", legalHolds.active());
        }
        // Stored JSON responses from folder-to-webhook file push rules (roadmap 13.20).
        if (!page.openedOnly()) {
            model.addAttribute("webhookResponses", folderWebhookService.listResponsesForFile(fileInfoId));
        }
        return "file-management/files/file-info-page.html";
    }

    /** A public file's bytes, under the same switch as the public list above. */
    @GetMapping("public-download/{id}")
    public ResponseEntity<?> downloadPublicFile(@PathVariable("id") int fileDetailsId,
                                                @RequestParam(value = "inline", required = false) String inline) {

        globalGeneralLogging.detail("download public fileDetails with id=" + fileDetailsId);

        FileDownloadDTO fileDownloadDTO = fileService.downloadPublicFile(fileDetailsId);
        downloadAudit.served(fileDownloadDTO, DownloadChannel.PUBLIC);
        return download(fileDownloadDTO, "1".equals(inline));
    }


    //GET_ALL_FILE_INFO_PAGE
    @PreAuthorize("hasAuthority('GET_ALL_FILE_INFO_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("file-info")
    public String getAllFileInfo(@AuthenticationPrincipal UserDetailsImpl userDetails, Model model,
                                 @RequestParam(name = "page-size", required = false) Integer pageSize,
                                 @RequestParam(name = "page-number", required = false) Integer pageNumber,
                                 @RequestParam(name = "search", required = false) String search,
                                 @RequestParam(name = "sort", required = false) String sort) {

        int principalId = userDetails.getId();
        FileOrder order = FileOrder.of(sort);
        globalGeneralLogging.detail("all file info, pageSize=" + pageSize + ",pageNumber=" + pageNumber
                + (search == null || search.isBlank() ? "" : ", filtered=true"));

        pageSize = PageRequests.size(pageSize, defaultPageSize);
        pageNumber = PageRequests.number(pageNumber);

        PageResponse<FileInfoDTO> files = fileService.getPageFileInfo(pageSize, pageNumber, search, order, principalId);

        model.addAttribute("files", files.content());
        model.addAttribute("pageSize", pageSize);
        model.addAttribute("pageNumber", pageNumber + 1);
        model.addAttribute("totalPages", files.totalPages());
        model.addAttribute("search", search);
        model.addAttribute("sort", order.key());
        return "file-management/files/file-info.html";
    }

    //DOWNLOAD_FILE
    @PreAuthorize("hasAuthority('DOWNLOAD_FILE') || hasAuthority('ADMIN')")
    @GetMapping("file-info/{fileInfoId}/file-details/{fileDetailsId}/download")
    public ResponseEntity<?> downloadFile(@AuthenticationPrincipal UserDetailsImpl userDetails, @PathVariable("fileInfoId") int fileInfoId,
                                                @PathVariable("fileDetailsId") int fileDetailsId,
                                                @RequestParam(value = "inline", required = false) String inline) {

        int principalId = userDetails.getId();
        globalGeneralLogging.detail("download fileDetails with id=" + fileDetailsId);

        FileDownloadDTO fileDownloadDTO = fileService.downloadFile(fileDetailsId, principalId);
        boolean shownInline = "1".equals(inline) && fileDownloadDTO.isInlineSafe();
        downloadAudit.served(fileDownloadDTO, shownInline ? DownloadChannel.PREVIEW : DownloadChannel.PAGE);
        return download(fileDownloadDTO, "1".equals(inline));
    }

    /**
     * One shape for every download (issue 13). {@code inline} is honoured only for a type the
     * browser renders without running anything - the service decides which - so a stored SVG or
     * anything mislabelled is saved, never executed on this origin. Two headers back that up:
     * {@code nosniff} stops the browser second-guessing the declared type, and a
     * {@code Content-Security-Policy} of {@code default-src 'none'} means that even a document
     * that did contain script would have nowhere to load anything from. (Not {@code sandbox}:
     * Chrome refuses to render a sandboxed PDF inline and downloads it instead, which would undo
     * the preview for the one type it is most used for.)
     */
    private static ResponseEntity<?> download(FileDownloadDTO file, boolean inlineRequested) {
        boolean inline = inlineRequested && file.isInlineSafe();
        String disposition = ContentDispositions.of(inline, file.getFileName());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.getContentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Security-Policy", "default-src 'none'")
                .body(file.getResource());
    }


    // SAVE_NEW_FILE_DETAILS_PAGE
    @PreAuthorize("hasAuthority('SAVE_NEW_FILE_DETAILS_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("file-info/{fileInfoId}/file-details/create")
    public String createFileDetailsPage(@PathVariable("fileInfoId") int fileInfoId, @RequestParam(name = "type", required = true) String type,
                                        @RequestParam(name = "id", required = true) Integer fileDetailsId,
                                        @RequestParam(name = "version-number", required = true) Integer version,
                                        @AuthenticationPrincipal UserDetailsImpl userDetails, Model model) {

        int principalId = userDetails.getId();
        globalGeneralLogging.detail("create file details page with type=" + type + ", fileDetailsId=" + fileDetailsId);

        if(type == null || !(type.equals("format") || type.equals("version"))) {
            throw new  InvalidDataException("type not correct, type=" + type);
        }

        boolean showMessage = false;
        boolean valid = false;
        String message = "";

        FileInfoDTO fileInfoDTO = fileService.getFileInfoDtoWithFileDetails(fileInfoId, principalId);
        if (type.equals("format")) {
            boolean matches = fileDetailsId != null && version != null
                    && fileInfoDTO.getFileDetailsDTOS().stream()
                            .anyMatch(d -> fileDetailsId.equals(d.getId()) && version.equals(d.getVersion()));
            if (!matches) {
                throw new InvalidDataException("invalid fileDetailsId=" + fileDetailsId + " for fileInfoId="
                        + fileInfoId + " and version=" + version);
            }
        }
        int lastVersion = fileInfoDTO.getLastVersion();
        int displayVersion = type.equals("version") ? lastVersion + 1 : version;
        FileUploadDTO fileUploadDTO = new FileUploadDTO();
        fileUploadDTO.setFileName(fileInfoDTO.getFileName());
        fileUploadDTO.setFileId(fileInfoDTO.getId());
        fileUploadDTO.setVersion(displayVersion);

        fileUploadDTO.setType(type);
        fileUploadDTO.setFileDetailsId(fileDetailsId);
        // With a form, a new format starts from the selected revision's document and a new version
        // starts from the file's newest revision (issue 194).
        Optional<MetadataForm> form = metadataForms.ofFilesIn(fileInfoDTO.getFolderId());
        model.addAttribute("metadataForm", form.orElse(null));
        if (form.isPresent()) {
            var tree = type.equals("format")
                    ? fileMetadataService.ofRevision(fileDetailsId, principalId).tree()
                    : fileMetadataService.ofFile(fileInfoId, principalId).tree();
            fileUploadDTO.setMetadata(metadataView.json(tree));
        }


        model.addAttribute("file", fileUploadDTO);
        model.addAttribute("lock", fileLockService.statusOf(fileInfoId, principalId));
        model.addAttribute("lastVersion", lastVersion);
        model.addAttribute("displayVersion", displayVersion);
        model.addAttribute("pageType", type);
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);
        addUploadLimits(model, principalId);


        return "file-management/files/new-file-details.html";
    }

    //SAVE_NEW_FILE_DETAILS
    @PreAuthorize("hasAuthority('SAVE_NEW_FILE_DETAILS') || hasAuthority('ADMIN')")
    @PostMapping("file-info/{fileInfoId}/file-details")
    public String createNewFileDetails(@AuthenticationPrincipal UserDetailsImpl userDetails,
                                       @PathVariable("fileInfoId") int fileInfoId,
                                       @ModelAttribute @Validated(InsertValidation.class) FileUploadDTO fileUploadDTO,
                                       BindingResult bindingResult,
                                       Model model) {

        int principalId = userDetails.getId();
        if (fileUploadDTO.getFileId() == null) {
            fileUploadDTO.setFileId(fileInfoId);
        } else if (!fileUploadDTO.getFileId().equals(fileInfoId)) {
            throw new InvalidDataException("fileId does not match path variable, fileId="
                    + fileUploadDTO.getFileId() + ", path=" + fileInfoId);
        }

        globalGeneralLogging.detail("save new file details, fileId=" + fileInfoId
                + ", type=" + fileUploadDTO.getType() + ", version=" + fileUploadDTO.getVersion());

        if(fileUploadDTO.getType() == null || !(fileUploadDTO.getType().equals("format") || fileUploadDTO.getType().equals("version"))) {
            throw new  InvalidDataException("type not correct, type=" + fileUploadDTO.getType());
        }

        logUpload(fileUploadDTO.getMultipartFile());

        boolean showMessage = true;
        boolean valid = false;
        String message = messages.get("form.saved");

        // No file part is a binding error (the field is @NotNull), answered below by name.
        MultipartFile uploaded = fileUploadDTO.getMultipartFile();
        String fileNameWithoutExtension = uploaded == null || uploaded.getOriginalFilename() == null
                ? null : FileNames.withoutExtension(uploaded.getOriginalFilename());
        fileUploadDTO.setFileNameWithoutExtension(fileNameWithoutExtension);
        if (bindingResult.hasErrors() || fileUploadDTO.getVersion() == null
                || !java.util.Objects.equals(fileNameWithoutExtension, fileUploadDTO.getFileName())) {
            // A new version or format carries the file's own name: say which name, rather than
            // that something somewhere was wrong. Keep the submitted DTO intact (issue 196).
            if (bindingResult.hasErrors()) {
                message = bindingMessage(bindingResult);
            } else if (fileUploadDTO.getVersion() == null) {
                message = messages.get("upload.invalid.versionMissing");
            } else {
                message = messages.get("upload.invalid.versionName",
                        uploaded == null ? "" : uploaded.getOriginalFilename(), fileUploadDTO.getFileName());
            }
            globalGeneralLogging.invalid(bindingResult);
        } else {
            try {
                fileService.createNewFileDetails(fileUploadDTO, principalId);
                valid = true;
            } catch (QuotaExceededException e) {
                globalGeneralLogging.detail("QuotaExceededException:" + e.getMessage());
                message = quotaExceededMessage(e);
            } catch (InvalidDataException e) {
                globalGeneralLogging.detail("InvalidDataException:" + e.getMessage());
                message = reasonOf(e);
            } catch (DuplicateResourceException e) {
                globalGeneralLogging.detail("DuplicateResourceException:" + e.getMessage());
                message = messages.get("fileDetails.duplicate");
            } catch (FileLockedException e) {
                globalGeneralLogging.detail("FileLockedException:" + e.getMessage());
                message = e.getMessageCode()
                        .map(code -> messages.get(code, e.getMessageArguments()))
                        .orElse(e.getMessage());
            }

        }

        FileInfoDTO liveFile = fileService.getFileInfoDtoWithFileDetails(fileInfoId, principalId);
        if (fileUploadDTO.getFileName() == null || fileUploadDTO.getFileName().isBlank()) {
            fileUploadDTO.setFileName(liveFile.getFileName());
        }
        int displayVersion = resolveDisplayVersion(fileUploadDTO, liveFile);

        model.addAttribute("file", fileUploadDTO);
        model.addAttribute("metadataForm", metadataForms.ofFilesIn(liveFile.getFolderId()).orElse(null));
        model.addAttribute("lock", fileLockService.statusOf(fileInfoId, principalId));
        model.addAttribute("lastVersion", liveFile.getLastVersion());
        model.addAttribute("displayVersion", displayVersion);
        model.addAttribute("pageType", fileUploadDTO.getType());
        model.addAttribute("showMessage", showMessage);
        model.addAttribute("valid", valid);
        model.addAttribute("message", message);
        addUploadLimits(model, principalId);


        return "file-management/files/new-file-details.html";
    }

    /**
     * Computes the version number shown on the new-version / new-format form without mutating the
     * submitted DTO or doing arithmetic on a null version (issue 196).
     */
    private static int resolveDisplayVersion(FileUploadDTO submitted, FileInfoDTO liveFile) {
        if ("version".equals(submitted.getType())) {
            return liveFile.getLastVersion() + 1;
        }
        if (submitted.getVersion() != null) {
            return submitted.getVersion();
        }
        if (submitted.getFileDetailsId() != null && liveFile.getFileDetailsDTOS() != null) {
            for (FileDetailsDTO details : liveFile.getFileDetailsDTOS()) {
                if (submitted.getFileDetailsId().equals(details.getId()) && details.getVersion() != null) {
                    return details.getVersion();
                }
            }
        }
        return liveFile.getLastVersion();
    }
}

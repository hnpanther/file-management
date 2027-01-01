package com.hnp.filemanagement.doccontrol.document.web;

import com.hnp.filemanagement.shared.web.ReturnTo;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentListService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentOrder;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.doccontrol.DocControlFeatureGuard;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlExcelExportService;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.doccontrol.core.web.DocControlPagination;
import com.hnp.filemanagement.doccontrol.core.web.DocControlUploads;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentTypeService;
import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ISO 9001 §7.5 Controlled Document Register, Multi-Approver Review Workflow & Signature Stamping Controller.
 */
@Controller
@RequestMapping("/document-control/documents")
public class ControlledDocumentController {

    private final DocControlFeatureGuard featureGuard;
    private final ControlledDocumentService documentService;
    private final ControlledDocumentListService documentLists;
    private final ControlledDocumentTypeService documentTypeService;
    private final DocControlDocumentPort documentPort;
    private final DocControlIdentityPort identityPort;
    private final DocControlExcelExportService excelExportService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;
    private final DocControlUploads uploads;

    public ControlledDocumentController(DocControlFeatureGuard featureGuard,
                                 ControlledDocumentService documentService,
                                 ControlledDocumentListService documentLists,
                                 ControlledDocumentTypeService documentTypeService,
                                 DocControlDocumentPort documentPort,
                                 DocControlIdentityPort identityPort,
                                 DocControlExcelExportService excelExportService,
                                 GlobalGeneralLogging globalGeneralLogging,
                                 UiMessages messages,
                                 DocControlUploads uploads) {
        this.featureGuard = featureGuard;
        this.documentService = documentService;
        this.documentLists = documentLists;
        this.documentTypeService = documentTypeService;
        this.documentPort = documentPort;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
        this.uploads = uploads;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PAGE') || hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportExcel(@RequestParam(name = "q", required = false) String q,
                                              @RequestParam(name = "status", required = false) String status,
                                              @RequestParam(name = "unitId", required = false) Integer unitId,
                                              @RequestParam(name = "documentType", required = false) String documentType,
                                              @RequestParam(name = "sort", required = false) String sort,
                                              @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportControlledDocuments(principal.getId(),
                        new ControlledDocumentListService.Filter(q, status, unitId, documentType), ControlledDocumentOrder.of(sort)),
                "controlled-documents.xlsx");
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PAGE') || hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(@RequestParam(name = "q", required = false) String q,
                       @RequestParam(name = "status", required = false) String status,
                       @RequestParam(name = "unitId", required = false) Integer unitId,
                       @RequestParam(name = "documentType", required = false) String documentType,
                       @RequestParam(name = "sort", required = false) String sort,
                       @RequestParam(name = "page", defaultValue = "1") int page,
                       @RequestParam(name = "size", defaultValue = "15") int size,
                       @AuthenticationPrincipal UserDetailsImpl principal,
                       Model model) {
        featureGuard.requireEnabled();
        ControlledDocumentOrder order = ControlledDocumentOrder.of(sort);
        ControlledDocumentListService.DocumentPage found = documentLists.page(principal.getId(),
                new ControlledDocumentListService.Filter(q, status, unitId, documentType), order, page, size);

        List<OrgUnitService.OrgUnitDTO> units = documentService.selectableUnits(principal.getId(), false);
        Integer userUnitId = identityPort.findUser(principal.getId())
                .map(DocControlIdentityPort.UserSummary::orgUnitId).orElse(null);
        var writeUnits = documentService.selectableUnits(principal.getId(), true);
        Integer previewUnitId = writeUnits.stream().anyMatch(unit -> Integer.valueOf(unit.id()).equals(userUnitId))
                ? userUnitId : (writeUnits.isEmpty() ? null : writeUnits.getFirst().id());

        model.addAttribute("documents", found.slice().items());
        model.addAttribute("pageSlice", found.slice());
        model.addAttribute("counts", found.counts());
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("sort", order.key());
        model.addAttribute("pageQuery", DocControlPagination.query("status", status, "unitId", unitId,
                "documentType", documentType, "sort", order.key()));
        model.addAttribute("selectedStatus", status == null ? "" : status);
        model.addAttribute("selectedUnitId", unitId);
        model.addAttribute("selectedType", documentType == null ? "" : documentType);
        model.addAttribute("units", units);
        model.addAttribute("writeUnits", writeUnits);
        model.addAttribute("userUnitId", userUnitId);
        var activeDocTypes = documentTypeService.listActive();
        String defaultDocType = activeDocTypes.isEmpty() ? "PR" : activeDocTypes.getFirst().codePrefix();
        model.addAttribute("activeDocTypes", activeDocTypes);
        model.addAttribute("allDocTypes", documentTypeService.listAll());
        model.addAttribute("docTypeTitles", documentTypeService.titleMap());
        model.addAttribute("defaultDocType", defaultDocType);
        model.addAttribute("nextCodePreview", documentService.peekNextCode(defaultDocType, previewUnitId));
        model.addAttribute("docControlRootFolderId", documentPort.configuredDocControlRootFolderId().orElse(null));
        return "document-control/documents-list.html";
    }

    /** The documents a picker offers for what was typed: the newest of those the person may see. */
    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/search")
    @ResponseBody
    public List<Map<String, Object>> search(@RequestParam(name = "q", defaultValue = "") String q,
                                            @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return documentLists.page(principal.getId(), new ControlledDocumentListService.Filter(q, null, null, null),
                        ControlledDocumentOrder.NEWEST, 1, 20).slice().items().stream()
                .map(d -> Map.<String, Object>of("id", d.id(), "label", d.code() + " — " + d.title())).toList();
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('DOC_CONTROL_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/next-code")
    @ResponseBody
    public Map<String, String> nextCodePreview(@RequestParam(name = "documentType", defaultValue = "PR") String documentType,
                                               @RequestParam(name = "ownerUnitId", required = false) Integer ownerUnitId,
                                               @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return Map.of("nextCode", documentService.previewCode(documentType, ownerUnitId, principal.getId()));
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('ADMIN')")
    @PostMapping
    public String create(@RequestParam("documentType") String documentType,
                         @RequestParam(name = "customCode", required = false) String customCode,
                         @RequestParam("title") String title,
                         @RequestParam(name = "ownerUnitId", required = false) Integer ownerUnitId,
                         @RequestParam(name = "fileInfoId", required = false) Integer fileInfoId,
                         @RequestParam(name = "initialFileDetailsId", required = false) Integer initialFileDetailsId,
                         @RequestParam(name = "documentFile", required = false) MultipartFile documentFile,
                         @RequestParam(name = "reviewCycleMonths", defaultValue = "12") int reviewCycleMonths,
                         @RequestParam(name = "confidentiality", defaultValue = "ORDINARY") Confidentiality confidentiality,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create controlled document type=" + documentType);
        try {
            ControlledDocumentService.ControlledDocumentDTO created;
            if (documentFile != null && !documentFile.isEmpty()) {
                created = documentService.createWithUpload(
                        documentType, customCode, title, ownerUnitId,
                        documentFile.getOriginalFilename(), documentFile.getContentType(), uploads.contentOf(documentFile),
                        reviewCycleMonths, confidentiality, principal.getId());
            } else {
                created = documentService.create(
                        documentType, customCode, title, ownerUnitId, null, fileInfoId,
                        initialFileDetailsId, reviewCycleMonths, confidentiality, principal.getId());
            }
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.created", created.code()));
            return "redirect:/document-control/documents/" + created.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
            return "redirect:/document-control/documents";
        }
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/legacy")
    public String registerLegacy(@RequestParam("documentType") String documentType,
                                 @RequestParam("existingCode") String existingCode,
                                 @RequestParam("title") String title,
                                 @RequestParam("ownerUnitId") int ownerUnitId,
                                 @RequestParam(name = "revisionLabel", defaultValue = "Rev-01") String revisionLabel,
                                 @RequestParam(name = "effectiveFrom", required = false) String effectiveFrom,
                                 @RequestParam(name = "reviewCycleMonths", defaultValue = "12") int reviewCycleMonths,
                                 @RequestParam(name = "confidentiality", defaultValue = "ORDINARY") Confidentiality confidentiality,
                                 @RequestParam("documentFile") MultipartFile documentFile,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("register legacy pre-coded IMS document code=" + existingCode);
        try {
            LocalDate effDate = (effectiveFrom == null || effectiveFrom.isBlank()) ? null : LocalDate.parse(effectiveFrom.trim());
            DocControlContent content = documentFile == null ? null : uploads.contentOf(documentFile);
            String fileName = documentFile == null ? null : documentFile.getOriginalFilename();
            String contentType = documentFile == null ? null : documentFile.getContentType();
            ControlledDocumentService.ControlledDocumentDTO created = documentService.registerLegacyEffectiveDocument(
                    documentType, existingCode, title, ownerUnitId, revisionLabel, effDate,
                    reviewCycleMonths, confidentiality, fileName, contentType, content, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.legacyRegistered", created.code()));
            return "redirect:/document-control/documents/" + created.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
            return "redirect:/document-control/documents";
        }
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PAGE') || hasAuthority('DOC_CONTROL_APPROVED_DOCS_PAGE') || hasAuthority('DOC_CONTROL_INBOX_PAGE') || hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('ADMIN')")
    @GetMapping("/{externalId}")
    public String detail(@PathVariable("externalId") String externalId,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         Model model, RedirectAttributes flash) {
        featureGuard.requireEnabled();
        var opened = documentService.openDocument(externalId, principal.getId());
        if (opened.isEmpty()) {
            flash.addFlashAttribute("dcError", messages.get("docControl.error.staleReview"));
            return "redirect:/document-control/inbox";
        }
        var doc = opened.get();
        model.addAttribute("doc", doc);
        // The person pickers of this page offer whoever is cleared for this document (issue 153).
        model.addAttribute("clearedFor", doc.externalId());
        var assignments = documentService.openAssignments(externalId, principal.getId());
        model.addAttribute("assignments", assignments.holders());
        model.addAttribute("mayRevise", assignments.mayRevise());
        model.addAttribute("authorTask", assignments.authorTask());
        var revisions = documentService.listRevisions(externalId, principal.getId());
        model.addAttribute("revisions", revisions);
        model.addAttribute("pendingPublication", revisions.stream().anyMatch(r -> "APPROVED".equals(r.status())));
        model.addAttribute("events", assignments.events());
        model.addAttribute("currentUserId", principal.getId());
        model.addAttribute("docTypeTitles", documentTypeService.titleMap());
        model.addAttribute("defaultRoute", documentTypeService.defaultRouteFor(doc.documentType()).orElse(null));
        return "document-control/document-detail.html";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PAGE') || hasAuthority('DOC_CONTROL_APPROVED_DOCS_PAGE') || hasAuthority('DOC_CONTROL_INBOX_PAGE') || hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('ADMIN')")
    @GetMapping("/{externalId}/revisions/{revExternalId}/download")
    public ResponseEntity<Resource> downloadRevision(@PathVariable("externalId") String externalId,
                                                   @PathVariable("revExternalId") String revExternalId,
                                                   @RequestParam(name = "signed", defaultValue = "false") boolean signed,
                                                   @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        DocControlDocumentPort.DownloadedDocument dl = documentService.downloadRevision(externalId, revExternalId, signed, principal.getId());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(dl.contentType()));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(dl.fileName(), StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(dl.content());
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions")
    public String addRevision(@PathVariable("externalId") String externalId,
                              @RequestParam(name = "fileDetailsId", required = false) Integer fileDetailsId,
                              @RequestParam(name = "documentFile", required = false) MultipartFile documentFile,
                              @RequestParam(name = "changeSummary", required = false) String changeSummary,
                              @AuthenticationPrincipal UserDetailsImpl principal,
                              RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("add revision to controlled document externalId=" + externalId);
        try {
            if (documentFile != null && !documentFile.isEmpty()) {
                documentService.addRevisionWithUpload(externalId, documentFile.getOriginalFilename(),
                        documentFile.getContentType(), uploads.contentOf(documentFile), changeSummary, principal.getId());
            } else {
                documentService.addRevision(externalId, fileDetailsId, changeSummary, principal.getId());
            }
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.revisionAdded"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/update-draft")
    public String updateDraftRevision(@PathVariable("externalId") String externalId,
                                      @PathVariable("revExternalId") String revExternalId,
                                      @RequestParam(name = "newTitle", required = false) String newTitle,
                                      @RequestParam(name = "fileDetailsId", required = false) Integer fileDetailsId,
                                      @RequestParam(name = "documentFile", required = false) MultipartFile documentFile,
                                      @RequestParam(name = "changeSummary", required = false) String changeSummary,
                                      @AuthenticationPrincipal UserDetailsImpl principal,
                                      RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("update draft revision externalId=" + revExternalId);
        try {
            if (documentFile != null && !documentFile.isEmpty()) {
                documentService.updateDraftRevisionWithUpload(externalId, revExternalId, newTitle,
                        documentFile.getOriginalFilename(), documentFile.getContentType(), uploads.contentOf(documentFile),
                        changeSummary, principal.getId());
            } else if (newTitle != null && !newTitle.isBlank()) {
                documentService.updateDraftRevisionWithUpload(externalId, revExternalId, newTitle,
                        null, null, null, changeSummary, principal.getId());
            } else {
                documentService.updateDraftRevision(externalId, revExternalId, fileDetailsId, changeSummary, principal.getId());
            }
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.draftUpdated"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/hand-over")
    public String handOverDraft(@PathVariable("externalId") String externalId,
                                @PathVariable("revExternalId") String revExternalId,
                                @RequestParam("toUserId") int toUserId,
                                @RequestParam("reason") String reason,
                                @AuthenticationPrincipal UserDetailsImpl principal,
                                RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("hand draft over externalId=" + revExternalId + " toUserId=" + toUserId);
        try {
            documentService.handOverDraft(externalId, revExternalId, toUserId, reason, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.handedOver"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SUBMIT_DRAFT') || hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/send-to-control")
    public String sendDraftToControlCheck(@PathVariable("externalId") String externalId,
                                          @PathVariable("revExternalId") String revExternalId,
                                          @RequestParam(name = "note", required = false) String note,
                                          @AuthenticationPrincipal UserDetailsImpl principal,
                                          RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("send draft revision to control check externalId=" + revExternalId);
        try {
            documentService.sendDraftToImsCheck(externalId, revExternalId, note, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.sentToControlCheck"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/submit")
    public String submitRevision(@PathVariable("externalId") String externalId,
                                 @PathVariable("revExternalId") String revExternalId,
                                 @RequestParam(name = "approvalMode", defaultValue = "SEQUENTIAL") String approvalMode,
                                 @RequestParam(name = "approverUserIds", required = false) List<Integer> approverUserIds,
                                 @RequestParam(name = "approverRoles", required = false) List<String> approverRoles,
                                 @RequestParam(name = "approverStages", required = false) List<Integer> approverStages,
                                 @RequestParam(name = "approverStageRules", required = false) List<String> approverStageRules,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("submit revision externalId=" + revExternalId + " mode=" + approvalMode);
        try {
            List<ControlledDocumentService.ApproverSpec> specs = new ArrayList<>();
            if (approverUserIds != null) {
                for (int i = 0; i < approverUserIds.size(); i++) {
                    Integer uid = approverUserIds.get(i);
                    if (uid == null || uid <= 0) {
                        continue;
                    }
                    String role = (approverRoles != null && i < approverRoles.size()) ? approverRoles.get(i) : null;
                    int stage = (approverStages != null && i < approverStages.size() && approverStages.get(i) != null)
                            ? approverStages.get(i) : (i + 1);
                    String rule = (approverStageRules != null && i < approverStageRules.size())
                            ? approverStageRules.get(i) : "ALL";
                    specs.add(new ControlledDocumentService.ApproverSpec(uid, role, stage, rule));
                }
            }
            documentService.submitRevisionForReview(externalId, revExternalId, approvalMode, specs, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.revisionSubmitted"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/approvers/add")
    public String addApprover(@PathVariable("externalId") String externalId,
                              @PathVariable("revExternalId") String revExternalId,
                              @RequestParam("approverUserId") int approverUserId,
                              @RequestParam(name = "roleLabel", required = false) String roleLabel,
                              @RequestParam(name = "stageNumber", defaultValue = "1") int stageNumber,
                              @RequestParam(name = "stageRule", defaultValue = "ALL") String stageRule,
                              @AuthenticationPrincipal UserDetailsImpl principal,
                              RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("add approver userId=" + approverUserId + " stage=" + stageNumber + " to revision=" + revExternalId);
        try {
            documentService.addApproverStep(externalId, revExternalId, approverUserId, roleLabel, stageNumber, stageRule, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.approverAdded"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/approvers/{stepExternalId}/replace")
    public String replaceApprover(@PathVariable("externalId") String externalId,
                                  @PathVariable("revExternalId") String revExternalId,
                                  @PathVariable("stepExternalId") String stepExternalId,
                                  @RequestParam("newApproverUserId") int newApproverUserId,
                                  @RequestParam("reason") String reason,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("replace approver step=" + stepExternalId + " with userId=" + newApproverUserId);
        try {
            documentService.replaceApproverStep(externalId, revExternalId, stepExternalId, newApproverUserId, reason, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.approverReplaced"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/approvers/{stepExternalId}/remove")
    public String removeApprover(@PathVariable("externalId") String externalId,
                                 @PathVariable("revExternalId") String revExternalId,
                                 @PathVariable("stepExternalId") String stepExternalId,
                                 @RequestParam("reason") String reason,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("remove approver step=" + stepExternalId);
        try {
            documentService.removeApproverStep(externalId, revExternalId, stepExternalId, reason, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.approverRemoved"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    // Whose decision it is, is the service's to check: the page that asks for it is enough to give it.
    @PreAuthorize("hasAuthority('DOC_CONTROL_INBOX_PAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/approvers/{stepExternalId}/decide")
    public String decideApproverStep(@PathVariable("externalId") String externalId,
                                     @PathVariable("revExternalId") String revExternalId,
                                     @PathVariable("stepExternalId") String stepExternalId,
                                     @RequestParam("approved") boolean approved,
                                     @RequestParam(name = "comment", required = false) String comment,
                                     @RequestParam(name = "returnTo", required = false) String returnTo,
                                     @AuthenticationPrincipal UserDetailsImpl principal,
                                     RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("decide approval step=" + stepExternalId + " approved=" + approved);
        try {
            documentService.decideApprovalStep(externalId, revExternalId, stepExternalId, approved, comment, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get(
                    approved ? "docControl.flash.document.stepApproved" : "docControl.flash.document.stepReturned"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:" + ReturnTo.within("/document-control", returnTo, "/document-control/documents/" + externalId);
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/return-draft")
    public String returnToDraft(@PathVariable("externalId") String externalId,
                                @PathVariable("revExternalId") String revExternalId,
                                @RequestParam("reason") String reason,
                                @AuthenticationPrincipal UserDetailsImpl principal,
                                RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("return revision to DRAFT externalId=" + revExternalId);
        try {
            documentService.returnRevisionToDraft(externalId, revExternalId, reason, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.returnedToDraft"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/approve")
    public String approveRevision(@PathVariable("externalId") String externalId,
                                  @PathVariable("revExternalId") String revExternalId,
                                  @RequestParam(name = "note", required = false) String note,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("approve revision externalId=" + revExternalId);
        try {
            documentService.approveRevision(externalId, revExternalId, note, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.revisionApproved"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/stamp-signatures")
    public String stampSignatures(@PathVariable("externalId") String externalId,
                                  @PathVariable("revExternalId") String revExternalId,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("stamp signatures onto controlled document docx rev=" + revExternalId);
        try {
            DocControlDocumentPort.StoredDocument stored = documentService.generateSignedDocx(externalId, revExternalId, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.signedGenerated", stored.fileName()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/publish")
    public String publishRevision(@PathVariable("externalId") String externalId,
                                  @PathVariable("revExternalId") String revExternalId,
                                  @RequestParam(name = "effectiveFrom", required = false) String effectiveFrom,
                                  @RequestParam(name = "stampSignatures", defaultValue = "false") boolean stampSignatures,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("publish effective revision externalId=" + revExternalId);
        try {
            LocalDate date = (effectiveFrom == null || effectiveFrom.isBlank()) ? null : LocalDate.parse(effectiveFrom.trim());
            documentService.publishRevision(externalId, revExternalId, date, stampSignatures, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.revisionPublished"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/obsolete")
    public String markObsolete(@PathVariable("externalId") String externalId,
                               @RequestParam("reason") String reason,
                               @AuthenticationPrincipal UserDetailsImpl principal,
                               RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("obsolete controlled document externalId=" + externalId);
        try {
            documentService.markObsolete(externalId, reason, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.document.obsoleted"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/documents/" + externalId;
    }

}

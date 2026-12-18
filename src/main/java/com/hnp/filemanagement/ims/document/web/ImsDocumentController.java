package com.hnp.filemanagement.ims.document.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * ISO 9001 §7.5 Controlled Document Register, Multi-Approver Review Workflow & Signature Stamping Controller.
 */
@Controller
@RequestMapping("/ims/documents")
public class ImsDocumentController {

    private final ImsFeatureGuard featureGuard;
    private final ImsControlledDocumentService documentService;
    private final OrgUnitService orgUnitService;
    private final ImsRecordEventService eventService;
    private final ImsDocumentPort documentPort;
    private final ImsIdentityPort identityPort;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public ImsDocumentController(ImsFeatureGuard featureGuard,
                                 ImsControlledDocumentService documentService,
                                 OrgUnitService orgUnitService,
                                 ImsRecordEventService eventService,
                                 ImsDocumentPort documentPort,
                                 ImsIdentityPort identityPort,
                                 GlobalGeneralLogging globalGeneralLogging,
                                 UiMessages messages) {
        this.featureGuard = featureGuard;
        this.documentService = documentService;
        this.orgUnitService = orgUnitService;
        this.eventService = eventService;
        this.documentPort = documentPort;
        this.identityPort = identityPort;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(@AuthenticationPrincipal UserDetailsImpl principal, Model model) {
        featureGuard.requireEnabled();
        model.addAttribute("documents", documentService.listVisible(principal.getId()));
        model.addAttribute("units", orgUnitService.listActive());
        model.addAttribute("writableFolders", documentPort.listWritableFolders(principal.getId()));
        model.addAttribute("imsRootFolderId", documentPort.configuredImsRootFolderId().orElse(null));
        model.addAttribute("readableFiles", documentPort.listReadableFiles("", principal.getId(), 50));
        return "ims/documents-list.html";
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping
    public String create(@RequestParam("documentType") String documentType,
                         @RequestParam(name = "customCode", required = false) String customCode,
                         @RequestParam("title") String title,
                         @RequestParam(name = "ownerUnitId", required = false) Integer ownerUnitId,
                         @RequestParam(name = "folderId", required = false) Integer folderId,
                         @RequestParam(name = "fileInfoId", required = false) Integer fileInfoId,
                         @RequestParam(name = "initialFileDetailsId", required = false) Integer initialFileDetailsId,
                         @RequestParam(name = "reviewCycleMonths", defaultValue = "12") int reviewCycleMonths,
                         @RequestParam(name = "confidentiality", defaultValue = "ORDINARY") ImsConfidentiality confidentiality,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create controlled document type=" + documentType);
        try {
            ImsControlledDocumentService.ControlledDocumentDTO created = documentService.create(
                    documentType, customCode, title, ownerUnitId, folderId, fileInfoId,
                    initialFileDetailsId, reviewCycleMonths, confidentiality, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.created", created.code()));
            return "redirect:/ims/documents/" + created.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
            return "redirect:/ims/documents";
        }
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('IMS_INBOX_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/{externalId}")
    public String detail(@PathVariable("externalId") String externalId,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         Model model) {
        featureGuard.requireEnabled();
        ImsControlledDocumentService.ControlledDocumentDTO doc = documentService.getByExternalId(externalId, principal.getId());
        model.addAttribute("doc", doc);
        model.addAttribute("revisions", documentService.listRevisions(externalId, principal.getId()));
        model.addAttribute("events", eventService.historyOf(ImsControlledDocumentService.SUBJECT_TYPE, doc.id()));
        model.addAttribute("readableFiles", documentPort.listReadableFiles("", principal.getId(), 50));
        model.addAttribute("users", identityPort.listActiveUsers());
        return "ims/document-detail.html";
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions")
    public String addRevision(@PathVariable("externalId") String externalId,
                              @RequestParam(name = "fileDetailsId", required = false) Integer fileDetailsId,
                              @RequestParam(name = "changeSummary", required = false) String changeSummary,
                              @AuthenticationPrincipal UserDetailsImpl principal,
                              RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("add revision to controlled document externalId=" + externalId);
        try {
            documentService.addRevision(externalId, fileDetailsId, changeSummary, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.revisionAdded"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/update-draft")
    public String updateDraftRevision(@PathVariable("externalId") String externalId,
                                      @PathVariable("revExternalId") String revExternalId,
                                      @RequestParam(name = "fileDetailsId", required = false) Integer fileDetailsId,
                                      @RequestParam(name = "changeSummary", required = false) String changeSummary,
                                      @AuthenticationPrincipal UserDetailsImpl principal,
                                      RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("update draft revision externalId=" + revExternalId);
        try {
            documentService.updateDraftRevision(externalId, revExternalId, fileDetailsId, changeSummary, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.draftUpdated"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/submit")
    public String submitRevision(@PathVariable("externalId") String externalId,
                                 @PathVariable("revExternalId") String revExternalId,
                                 @RequestParam(name = "approverUserIds", required = false) List<Integer> approverUserIds,
                                 @RequestParam(name = "approverRoles", required = false) List<String> approverRoles,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("submit revision externalId=" + revExternalId);
        try {
            List<ImsControlledDocumentService.ApproverSpec> specs = new ArrayList<>();
            if (approverUserIds != null) {
                for (int i = 0; i < approverUserIds.size(); i++) {
                    Integer uid = approverUserIds.get(i);
                    if (uid == null || uid <= 0) {
                        continue;
                    }
                    String role = (approverRoles != null && i < approverRoles.size()) ? approverRoles.get(i) : null;
                    specs.add(new ImsControlledDocumentService.ApproverSpec(uid, role));
                }
            }
            documentService.submitRevisionForReview(externalId, revExternalId, specs, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.revisionSubmitted"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/approvers/add")
    public String addApprover(@PathVariable("externalId") String externalId,
                              @PathVariable("revExternalId") String revExternalId,
                              @RequestParam("approverUserId") int approverUserId,
                              @RequestParam(name = "roleLabel", required = false) String roleLabel,
                              @AuthenticationPrincipal UserDetailsImpl principal,
                              RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("add approver userId=" + approverUserId + " to revision=" + revExternalId);
        try {
            documentService.addApproverStep(externalId, revExternalId, approverUserId, roleLabel, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.approverAdded"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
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
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.approverReplaced"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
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
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.approverRemoved"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_TASK_ACTION') || hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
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
            flash.addFlashAttribute("imsSuccess", messages.get(
                    approved ? "ims.flash.document.stepApproved" : "ims.flash.document.stepReturned"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:" + ((returnTo != null && returnTo.startsWith("/ims")) ? returnTo : "/ims/documents/" + externalId);
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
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
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.returnedToDraft"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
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
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.revisionApproved"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/stamp-signatures")
    public String stampSignatures(@PathVariable("externalId") String externalId,
                                  @PathVariable("revExternalId") String revExternalId,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("stamp signatures onto controlled document docx rev=" + revExternalId);
        try {
            ImsDocumentPort.StoredDocument stored = documentService.generateSignedDocx(externalId, revExternalId, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.signedGenerated", stored.fileName()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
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
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.revisionPublished"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/obsolete")
    public String markObsolete(@PathVariable("externalId") String externalId,
                               @RequestParam("reason") String reason,
                               @AuthenticationPrincipal UserDetailsImpl principal,
                               RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("obsolete controlled document externalId=" + externalId);
        try {
            documentService.markObsolete(externalId, reason, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.obsoleted"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/documents/" + externalId;
    }
}

package com.hnp.filemanagement.ims.document.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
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

/**
 * ISO 9001 §7.5 Controlled Document Register & Lifecycle Controller (roadmap 8.19).
 */
@Controller
@RequestMapping("/ims/documents")
public class ImsDocumentController {

    private final ImsFeatureGuard featureGuard;
    private final ImsControlledDocumentService documentService;
    private final OrgUnitService orgUnitService;
    private final ImsRecordEventService eventService;
    private final ImsDocumentPort documentPort;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public ImsDocumentController(ImsFeatureGuard featureGuard,
                                 ImsControlledDocumentService documentService,
                                 OrgUnitService orgUnitService,
                                 ImsRecordEventService eventService,
                                 ImsDocumentPort documentPort,
                                 GlobalGeneralLogging globalGeneralLogging,
                                 UiMessages messages) {
        this.featureGuard = featureGuard;
        this.documentService = documentService;
        this.orgUnitService = orgUnitService;
        this.eventService = eventService;
        this.documentPort = documentPort;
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

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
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
    @PostMapping("/{externalId}/revisions/{revExternalId}/submit")
    public String submitRevision(@PathVariable("externalId") String externalId,
                                 @PathVariable("revExternalId") String revExternalId,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("submit revision externalId=" + revExternalId);
        documentService.submitRevisionForReview(externalId, revExternalId, principal.getId());
        flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.revisionSubmitted"));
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
        documentService.approveRevision(externalId, revExternalId, note, principal.getId());
        flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.document.revisionApproved"));
        return "redirect:/ims/documents/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/revisions/{revExternalId}/publish")
    public String publishRevision(@PathVariable("externalId") String externalId,
                                  @PathVariable("revExternalId") String revExternalId,
                                  @RequestParam(name = "effectiveFrom", required = false) String effectiveFrom,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("publish effective revision externalId=" + revExternalId);
        try {
            LocalDate date = (effectiveFrom == null || effectiveFrom.isBlank()) ? null : LocalDate.parse(effectiveFrom.trim());
            documentService.publishRevision(externalId, revExternalId, date, principal.getId());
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

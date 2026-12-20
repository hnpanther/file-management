package com.hnp.filemanagement.ims.audit.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsDocumentLinkService;
import com.hnp.filemanagement.ims.core.domain.ImsExcelExportService;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.ImsStandardService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.core.web.ImsPagination;
import com.hnp.filemanagement.ims.document.domain.DocxTemplateEngine;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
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
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;

/**
 * ISO 19011 Audit Programmes, Sessions, Findings, Evidence Links, and Report Issuance (roadmap 8.16).
 */
@Controller
@RequestMapping("/ims/audits")
public class ImsAuditController {

    private final ImsFeatureGuard featureGuard;
    private final ImsAuditService auditService;
    private final ImsCapaService capaService;
    private final OrgUnitService orgUnitService;
    private final ImsStandardService standardService;
    private final ImsDocumentLinkService linkService;
    private final ImsRecordEventService eventService;
    private final ImsDocumentPort documentPort;
    private final ImsIdentityPort identityPort;
    private final ImsExcelExportService excelExportService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public ImsAuditController(ImsFeatureGuard featureGuard,
                              ImsAuditService auditService,
                              ImsCapaService capaService,
                              OrgUnitService orgUnitService,
                              ImsStandardService standardService,
                              ImsDocumentLinkService linkService,
                              ImsRecordEventService eventService,
                              ImsDocumentPort documentPort,
                              ImsIdentityPort identityPort,
                              ImsExcelExportService excelExportService,
                              GlobalGeneralLogging globalGeneralLogging,
                              UiMessages messages) {
        this.featureGuard = featureGuard;
        this.auditService = auditService;
        this.capaService = capaService;
        this.orgUnitService = orgUnitService;
        this.standardService = standardService;
        this.linkService = linkService;
        this.eventService = eventService;
        this.documentPort = documentPort;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportProgrammesExcel(@RequestParam(name = "q", required = false) String q,
                                                        @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportAuditProgrammes(principal.getId(), q),
                "ims-audit-programmes.xlsx");
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String programmes(@RequestParam(name = "q", required = false) String q,
                             @RequestParam(name = "page", defaultValue = "1") int page,
                             @RequestParam(name = "size", defaultValue = "15") int size,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             Model model) {
        featureGuard.requireEnabled();
        List<ImsAuditService.ProgrammeDTO> filtered = auditService.listProgrammes(principal.getId()).stream()
                .filter(p -> ImsPagination.matches(q, p.code(), p.title(), p.auditType(), p.status(), p.ownerUnitName()))
                .toList();
        ImsPagination.PageSlice<ImsAuditService.ProgrammeDTO> slice = ImsPagination.slice(filtered, page, size);
        model.addAttribute("programmes", slice.items());
        model.addAttribute("pageSlice", slice);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("units", auditService.programmeUnits(principal.getId()));
        model.addAttribute("users", identityPort.listActiveUsers());
        return "ims/audits-list.html";
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping
    public String createProgramme(@RequestParam(name = "jalaliYear", defaultValue = "0") int jalaliYear,
                                  @RequestParam("auditType") String auditType,
                                  @RequestParam("title") String title,
                                  @RequestParam(name = "scope", required = false) String scope,
                                  @RequestParam(name = "objectives", required = false) String objectives,
                                  @RequestParam(name = "ownerUnitId", required = false) Integer ownerUnitId,
                                  @RequestParam(name = "coordinatorUserId", required = false) Integer coordinatorUserId,
                                  @RequestParam(name = "plannedStartDate", required = false) String plannedStart,
                                  @RequestParam(name = "plannedEndDate", required = false) String plannedEnd,
                                  @RequestParam(name = "confidentiality", defaultValue = "ORDINARY") ImsConfidentiality confidentiality,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create audit programme title=" + title);
        try {
            ImsAuditService.ProgrammeDTO created = auditService.createProgramme(
                    jalaliYear, auditType, title, scope, objectives, ownerUnitId, coordinatorUserId,
                    parseDate(plannedStart), parseDate(plannedEnd), confidentiality, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.audit.programmeCreated", created.code()));
            return "redirect:/ims/audits/" + created.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
            return "redirect:/ims/audits";
        }
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/{externalId}")
    public String programmeDetail(@PathVariable("externalId") String externalId,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  Model model) {
        featureGuard.requireEnabled();
        ImsAuditService.ProgrammeDTO programme = auditService.openProgramme(externalId, principal.getId());
        model.addAttribute("programme", programme);
        model.addAttribute("sessions", auditService.listSessions(externalId, principal.getId()));
        model.addAttribute("events", eventService.historyOf(ImsAuditService.SUBJECT_PROGRAMME, programme.id()));
        model.addAttribute("units", orgUnitService.listActive());
        model.addAttribute("users", identityPort.listActiveUsers());
        model.addAttribute("editions", standardService.listEditions());
        return "ims/audit-programme-detail.html";
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_MANAGE') || hasAuthority('IMS_AUDIT_APPROVE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/transition")
    public String transitionProgramme(@PathVariable("externalId") String externalId,
                                      @RequestParam("targetStatus") String targetStatus,
                                      @RequestParam(name = "reason", required = false) String reason,
                                      @AuthenticationPrincipal UserDetailsImpl principal,
                                      RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("transition programme externalId=" + externalId + " to=" + targetStatus);
        try {
            auditService.transitionProgramme(externalId, targetStatus, reason, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.audit.programmeTransitioned"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/audits/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{programmeExternalId}/sessions")
    public String createSession(@PathVariable("programmeExternalId") String programmeExternalId,
                                @RequestParam("title") String title,
                                @RequestParam(name = "auditedUnitId", required = false) Integer auditedUnitId,
                                @RequestParam(name = "leadAuditorUserId", required = false) Integer leadAuditorUserId,
                                @RequestParam(name = "standardEditionId", required = false) Integer standardEditionId,
                                @RequestParam(name = "plannedDate", required = false) String plannedDate,
                                @RequestParam(name = "summary", required = false) String summary,
                                @AuthenticationPrincipal UserDetailsImpl principal,
                                RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create audit session under programme=" + programmeExternalId);
        try {
            ImsAuditService.SessionDTO s = auditService.createSession(programmeExternalId, title, auditedUnitId,
                    leadAuditorUserId, standardEditionId, parseDate(plannedDate), summary, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.audit.sessionCreated", s.code()));
            return "redirect:/ims/audits/sessions/" + s.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
            return "redirect:/ims/audits/" + programmeExternalId;
        }
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/sessions/{sessionExternalId}")
    public String sessionDetail(@PathVariable("sessionExternalId") String sessionExternalId,
                                @AuthenticationPrincipal UserDetailsImpl principal,
                                Model model) {
        featureGuard.requireEnabled();
        ImsAuditService.SessionDTO session = auditService.openSession(sessionExternalId, principal.getId());
        model.addAttribute("auditSession", session);
        model.addAttribute("findings", auditService.listFindings(sessionExternalId, principal.getId()));
        model.addAttribute("reports", auditService.listReportRevisions(sessionExternalId, principal.getId()));
        model.addAttribute("links", linkService.listForSubject(ImsAuditService.SUBJECT_SESSION, session.id(), principal.getId()));
        model.addAttribute("events", eventService.historyOf(ImsAuditService.SUBJECT_SESSION, session.id()));
        model.addAttribute("clauses", standardService.listClauses(session.standardEditionId()));
        model.addAttribute("readableFiles", documentPort.listReadableFiles("", principal.getId(), 50));
        model.addAttribute("writableFolders", documentPort.listWritableFolders(principal.getId()));
        model.addAttribute("users", identityPort.listActiveUsers());
        return "ims/audit-session-detail.html";
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_MANAGE') || hasAuthority('IMS_AUDIT_APPROVE') || hasAuthority('ADMIN')")
    @PostMapping("/sessions/{sessionExternalId}/transition")
    public String transitionSession(@PathVariable("sessionExternalId") String sessionExternalId,
                                    @RequestParam("targetStatus") String targetStatus,
                                    @RequestParam(name = "reason", required = false) String reason,
                                    @AuthenticationPrincipal UserDetailsImpl principal,
                                    RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("transition audit session externalId=" + sessionExternalId + " to=" + targetStatus);
        try {
            auditService.transitionSession(sessionExternalId, targetStatus, reason, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.audit.sessionTransitioned"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/audits/sessions/" + sessionExternalId;
    }

    @PreAuthorize("hasAuthority('IMS_FINDING_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/sessions/{sessionExternalId}/findings")
    public String createFinding(@PathVariable("sessionExternalId") String sessionExternalId,
                                @RequestParam("findingType") String findingType,
                                @RequestParam(name = "clauseId", required = false) Integer clauseId,
                                @RequestParam("title") String title,
                                @RequestParam("description") String description,
                                @RequestParam(name = "requirementText", required = false) String requirementText,
                                @RequestParam(name = "objectiveEvidence", required = false) String objectiveEvidence,
                                @RequestParam(name = "confidentiality", defaultValue = "ORDINARY") ImsConfidentiality confidentiality,
                                @AuthenticationPrincipal UserDetailsImpl principal,
                                RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create finding in session=" + sessionExternalId + " type=" + findingType);
        try {
            ImsAuditService.FindingDTO f = auditService.createFinding(sessionExternalId, findingType, clauseId,
                    title, description, requirementText, objectiveEvidence, confidentiality, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.audit.findingCreated", f.code()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/audits/sessions/" + sessionExternalId;
    }

    @PreAuthorize("hasAuthority('IMS_FINDING_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/findings/{findingExternalId}/submit")
    public String submitFinding(@PathVariable("findingExternalId") String findingExternalId,
                                @RequestParam("sessionExternalId") String sessionExternalId,
                                @AuthenticationPrincipal UserDetailsImpl principal,
                                RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("submit finding externalId=" + findingExternalId);
        auditService.submitFinding(findingExternalId, principal.getId());
        flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.audit.findingSubmitted"));
        return "redirect:/ims/audits/sessions/" + sessionExternalId;
    }

    @PreAuthorize("hasAuthority('IMS_FINDING_APPROVE') || hasAuthority('ADMIN')")
    @PostMapping("/findings/{findingExternalId}/review")
    public String reviewFinding(@PathVariable("findingExternalId") String findingExternalId,
                                @RequestParam("sessionExternalId") String sessionExternalId,
                                @RequestParam("approve") boolean approve,
                                @RequestParam(name = "note", required = false) String note,
                                @AuthenticationPrincipal UserDetailsImpl principal,
                                RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("review finding externalId=" + findingExternalId + " approve=" + approve);
        try {
            auditService.reviewFinding(findingExternalId, approve, note, principal.getId());
            flash.addFlashAttribute("imsSuccess", approve
                    ? messages.get("ims.flash.audit.findingApproved")
                    : messages.get("ims.flash.audit.findingReturned"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/audits/sessions/" + sessionExternalId;
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/findings/{findingExternalId}/open-capa")
    public String openCapaFromFinding(@PathVariable("findingExternalId") String findingExternalId,
                                      @RequestParam(name = "ownerUserId", required = false) Integer ownerUserId,
                                      @RequestParam(name = "dueDate", required = false) String dueDate,
                                      @RequestParam("sessionExternalId") String sessionExternalId,
                                      @AuthenticationPrincipal UserDetailsImpl principal,
                                      RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("open CAPA from finding externalId=" + findingExternalId);
        try {
            ImsCapaService.ActionCaseDTO c = capaService.createFromFinding(
                    findingExternalId, ownerUserId, parseDate(dueDate), principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.capa.created", c.code()));
            return "redirect:/ims/capa/" + c.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
            return "redirect:/ims/audits/sessions/" + sessionExternalId;
        }
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/sessions/{sessionExternalId}/links")
    public String linkEvidence(@PathVariable("sessionExternalId") String sessionExternalId,
                               @RequestParam(name = "evidenceFile", required = false) MultipartFile evidenceFile,
                               @RequestParam(name = "fileInfoId", required = false) Integer fileInfoId,
                               @RequestParam(name = "fileDetailsId", required = false) Integer fileDetailsId,
                               @RequestParam(name = "purpose", defaultValue = "EVIDENCE") String purpose,
                               @RequestParam(name = "rawReference", required = false) String rawReference,
                               @RequestParam(name = "note", required = false) String note,
                               @AuthenticationPrincipal UserDetailsImpl principal,
                               RedirectAttributes flash) {
        featureGuard.requireEnabled();
        ImsAuditService.SessionDTO s = auditService.getSession(sessionExternalId, principal.getId());
        globalGeneralLogging.detail("attach evidence to audit session id=" + s.id());
        try {
            if (evidenceFile != null && !evidenceFile.isEmpty()) {
                ImsDocumentPort.StoredDocument stored = auditService.uploadSessionEvidence(
                        sessionExternalId, evidenceFile.getOriginalFilename(), evidenceFile.getContentType(),
                        evidenceFile.getBytes(), purpose, rawReference, note, principal.getId());
                linkService.linkDocument(ImsAuditService.SUBJECT_SESSION, s.id(),
                        stored.fileInfoId(), stored.fileDetailsId(), purpose, rawReference, note, principal.getId());
            } else {
                linkService.linkDocument(ImsAuditService.SUBJECT_SESSION, s.id(), fileInfoId, fileDetailsId,
                        purpose, rawReference, note, principal.getId());
            }
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.audit.linkAdded"));
        } catch (IOException | RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/audits/sessions/" + sessionExternalId;
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_APPROVE') || hasAuthority('ADMIN')")
    @PostMapping("/sessions/{sessionExternalId}/reports")
    public String issueReport(@PathVariable("sessionExternalId") String sessionExternalId,
                              @RequestParam(name = "formCode", required = false) String formCode,
                              @RequestParam(name = "reason", required = false) String reason,
                              @RequestParam(name = "targetFolderId", required = false) Integer targetFolderId,
                              @AuthenticationPrincipal UserDetailsImpl principal,
                              RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("issue frozen audit report for session=" + sessionExternalId);
        try {
            ImsAuditService.ReportRevisionDTO rev = auditService.issueReportRevision(
                    sessionExternalId, formCode, reason, targetFolderId, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.audit.reportIssued", rev.revisionNumber()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/audits/sessions/" + sessionExternalId;
    }

    @PreAuthorize("hasAuthority('IMS_AUDIT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/sessions/{sessionExternalId}/report.docx")
    public ResponseEntity<byte[]> downloadReportDocx(@PathVariable("sessionExternalId") String sessionExternalId,
                                                     @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        ImsAuditService.SessionDTO s = auditService.getSession(sessionExternalId, principal.getId());
        byte[] bytes = auditService.exportSessionReportDocx(sessionExternalId, principal.getId());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(DocxTemplateEngine.DOCX_CONTENT_TYPE));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename(s.code() + "-report.docx", StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    private static LocalDate parseDate(String s) {
        return (s == null || s.isBlank()) ? null : LocalDate.parse(s.trim());
    }
}

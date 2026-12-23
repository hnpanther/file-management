package com.hnp.filemanagement.ims.capa.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsDocumentLinkService;
import com.hnp.filemanagement.ims.core.domain.ImsExcelExportService;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.ImsTaskOversight;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.core.web.ImsPagination;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.task.domain.WorkTaskPriority;
import com.hnp.filemanagement.task.domain.WorkTaskService;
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
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * ISO 9001 §10.2 CAPA (Corrective Action & Improvement) web controller (roadmap 8.17).
 */
@Controller
@RequestMapping("/ims/capa")
public class ImsCapaController {

    private final ImsFeatureGuard featureGuard;
    private final ImsCapaService capaService;
    private final WorkTaskService workTaskService;
    private final ImsTaskOversight oversight;
    private final OrgUnitService orgUnitService;
    private final ImsDocumentLinkService linkService;
    private final ImsRecordEventService eventService;
    private final ImsDocumentPort documentPort;
    private final ImsIdentityPort identityPort;
    private final ImsExcelExportService excelExportService;
    private final Clock clock;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public ImsCapaController(ImsFeatureGuard featureGuard,
                             ImsCapaService capaService,
                             WorkTaskService workTaskService,
                             ImsTaskOversight oversight,
                             OrgUnitService orgUnitService,
                             ImsDocumentLinkService linkService,
                             ImsRecordEventService eventService,
                             ImsDocumentPort documentPort,
                             ImsIdentityPort identityPort,
                             ImsExcelExportService excelExportService,
                             Clock clock,
                             GlobalGeneralLogging globalGeneralLogging,
                             UiMessages messages) {
        this.featureGuard = featureGuard;
        this.capaService = capaService;
        this.workTaskService = workTaskService;
        this.oversight = oversight;
        this.orgUnitService = orgUnitService;
        this.linkService = linkService;
        this.eventService = eventService;
        this.documentPort = documentPort;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
        this.clock = clock;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportExcel(@RequestParam(name = "q", required = false) String q,
                                              @RequestParam(name = "view", required = false) String view,
                                              @RequestParam(name = "unitId", required = false) Integer unitId,
                                              @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportCapaCases(principal.getId(),
                        new ImsCapaService.Filter(q, ImsCapaService.View.of(view), unitId)),
                "ims-capa-cases.xlsx");
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(@RequestParam(name = "q", required = false) String q,
                       @RequestParam(name = "view", required = false) String view,
                       @RequestParam(name = "unitId", required = false) Integer unitId,
                       @RequestParam(name = "page", defaultValue = "1") int page,
                       @RequestParam(name = "size", defaultValue = "15") int size,
                       @AuthenticationPrincipal UserDetailsImpl principal,
                       Model model) {
        featureGuard.requireEnabled();
        var chosen = ImsCapaService.View.of(view);
        var found = capaService.page(principal.getId(), new ImsCapaService.Filter(q, chosen, unitId), page, size);
        model.addAttribute("cases", found.slice().items());
        model.addAttribute("pageSlice", found.slice());
        model.addAttribute("counts", found.counts());
        model.addAttribute("view", chosen.key());
        model.addAttribute("selectedUnitId", unitId);
        model.addAttribute("pageQuery", ImsPagination.query("view", chosen.key(), "unitId", unitId));
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("units", orgUnitService.listActive());
        return "ims/capa-list.html";
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping
    public String create(@RequestParam("caseType") String caseType,
                         @RequestParam(name = "severity", defaultValue = "NONE") String severity,
                         @RequestParam(name = "priority", defaultValue = "MEDIUM") String priority,
                         @RequestParam("title") String title,
                         @RequestParam("problemStatement") String problemStatement,
                         @RequestParam(name = "immediateCorrection", required = false) String immediateCorrection,
                         @RequestParam(name = "ownerUnitId", required = false) Integer ownerUnitId,
                         @RequestParam(name = "ownerUserId", required = false) Integer ownerUserId,
                         @RequestParam(name = "dueDate", required = false) String dueDate,
                         @RequestParam(name = "effectivenessCriteria", required = false) String effectivenessCriteria,
                         @RequestParam(name = "mocRequired", defaultValue = "false") boolean mocRequired,
                         @RequestParam(name = "confidentiality", defaultValue = "ORDINARY") ImsConfidentiality confidentiality,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create CAPA case type=" + caseType);
        try {
            ImsCapaService.ActionCaseDTO created = capaService.createManual(
                    caseType, severity, priority, title, problemStatement, immediateCorrection,
                    ownerUnitId, ownerUserId, parseDate(dueDate), effectivenessCriteria,
                    mocRequired, confidentiality, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.capa.created", created.code()));
            return "redirect:/ims/capa/" + created.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
            return "redirect:/ims/capa";
        }
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/{externalId}")
    public String detail(@PathVariable("externalId") String externalId,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         Model model) {
        featureGuard.requireEnabled();
        ImsCapaService.ActionCaseDTO actionCase = capaService.openCase(externalId, principal.getId());
        model.addAttribute("actionCase", actionCase);
        model.addAttribute("rootCauses", capaService.listRootCauses(externalId, principal.getId()));
        model.addAttribute("tasks", workTaskService.listForSubject(ImsCapaService.SUBJECT_TYPE, actionCase.id()));
        var waiting = workTaskService.pendingExtensions().stream()
                .filter(e -> ImsCapaService.SUBJECT_TYPE.equals(e.task().subjectType()) && e.task().subjectId() == actionCase.id())
                .toList();
        model.addAttribute("extensionRequests", oversight.answerableBy(principal.getId(), waiting));
        model.addAttribute("assessments", capaService.listAssessments(externalId, principal.getId()));
        model.addAttribute("links", linkService.listForSubject(ImsCapaService.SUBJECT_TYPE, actionCase.id(), principal.getId()));
        model.addAttribute("events", eventService.historyOf(ImsCapaService.SUBJECT_TYPE, actionCase.id()));
        model.addAttribute("nextSteps", capaService.nextSteps(actionCase));
        model.addAttribute("assessable", capaService.isAssessable(actionCase));
        model.addAttribute("currentUserId", principal.getId());
        model.addAttribute("viewerAdmin", identityPort.isAdmin(principal.getId()));
        return "ims/capa-detail.html";
    }

    /** The files a picker offers as evidence: those the person may read, each at its latest revision. */
    @PreAuthorize("hasAuthority('IMS_CAPA_MANAGE') || hasAuthority('ADMIN')")
    @GetMapping("/files")
    @ResponseBody
    public List<Map<String, Object>> searchFiles(@RequestParam(name = "q", defaultValue = "") String q,
                                                 @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return documentPort.listReadableFiles(q, principal.getId(), 20).stream()
                .map(f -> Map.<String, Object>of("id", f.fileInfoId() + ":" + f.fileDetailsId(),
                        "label", f.fileName() + " v" + f.version() + " — " + f.folderPath())).toList();
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/transition")
    public String transition(@PathVariable("externalId") String externalId,
                             @RequestParam("targetStatus") String targetStatus,
                             @RequestParam(name = "note", required = false) String note,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("transition CAPA case externalId=" + externalId + " to=" + targetStatus);
        try {
            capaService.transition(externalId, targetStatus, note, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.capa.transitioned"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/capa/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/root-causes")
    public String addRootCause(@PathVariable("externalId") String externalId,
                               @RequestParam("method") String method,
                               @RequestParam("analysisText") String analysisText,
                               @AuthenticationPrincipal UserDetailsImpl principal,
                               RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("add root cause to CAPA externalId=" + externalId);
        try {
            capaService.addRootCause(externalId, method, analysisText, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.capa.rootCauseAdded"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/capa/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/tasks")
    public String addTask(@PathVariable("externalId") String externalId,
                          @RequestParam("title") String title,
                          @RequestParam(name = "description", required = false) String description,
                          @RequestParam(name = "assigneeUserId", required = false) Integer assigneeUserId,
                          @RequestParam(name = "verifierUserId", required = false) Integer verifierUserId,
                          @RequestParam(name = "priority", defaultValue = "MEDIUM") WorkTaskPriority priority,
                          @RequestParam(name = "dueDate", required = false) String dueDate,
                          @AuthenticationPrincipal UserDetailsImpl principal,
                          RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("add action task to CAPA externalId=" + externalId);
        try {
            Instant due = dueDate == null || dueDate.isBlank() ? null
                    : LocalDate.parse(dueDate.trim()).atTime(23, 59).atZone(clock.getZone()).toInstant();
            capaService.addActionTask(externalId, title, description, assigneeUserId, verifierUserId,
                    priority, due, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.capa.taskAdded"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/capa/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_EFFECTIVENESS') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/effectiveness")
    public String recordEffectiveness(@PathVariable("externalId") String externalId,
                                      @RequestParam("decision") String decision,
                                      @RequestParam(name = "scorePercent", required = false) Integer scorePercent,
                                      @RequestParam(name = "criteria", required = false) String criteria,
                                      @RequestParam(name = "notes", required = false) String notes,
                                      @AuthenticationPrincipal UserDetailsImpl principal,
                                      RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("record effectiveness on CAPA externalId=" + externalId + " decision=" + decision);
        try {
            capaService.recordEffectiveness(externalId, decision, scorePercent, criteria, notes, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.capa.effectivenessRecorded"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/capa/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_CAPA_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/links")
    public String linkDocument(@PathVariable("externalId") String externalId,
                               @RequestParam(name = "fileInfoId", required = false) Integer fileInfoId,
                               @RequestParam(name = "fileDetailsId", required = false) Integer fileDetailsId,
                               @RequestParam(name = "file", required = false) String file,
                               @RequestParam(name = "purpose", defaultValue = "EVIDENCE") String purpose,
                               @RequestParam(name = "rawReference", required = false) String rawReference,
                               @RequestParam(name = "note", required = false) String note,
                               @AuthenticationPrincipal UserDetailsImpl principal,
                               RedirectAttributes flash) {
        featureGuard.requireEnabled();
        ImsCapaService.ActionCaseDTO c = capaService.getByExternalId(externalId, principal.getId());
        globalGeneralLogging.detail("link DMS document to CAPA case id=" + c.id());
        try {
            capaService.requireWriteAccess(externalId, principal.getId());
            // What the page's picker gives: the file and the revision of it, as searchFiles names them.
            if (file != null && file.matches("\\d{1,9}:\\d{1,9}")) {
                fileInfoId = Integer.valueOf(file.substring(0, file.indexOf(':')));
                fileDetailsId = Integer.valueOf(file.substring(file.indexOf(':') + 1));
            }
            linkService.linkDocument(ImsCapaService.SUBJECT_TYPE, c.id(), fileInfoId, fileDetailsId,
                    purpose, rawReference, note, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.capa.linkAdded"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/capa/" + externalId;
    }

    private static LocalDate parseDate(String s) {
        return (s == null || s.isBlank()) ? null : LocalDate.parse(s.trim());
    }
}

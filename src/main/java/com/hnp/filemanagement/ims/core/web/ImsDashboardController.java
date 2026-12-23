package com.hnp.filemanagement.ims.core.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.core.domain.ImsExcelExportService;
import com.hnp.filemanagement.ims.core.domain.ImsTaskOversight;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentListService;
import com.hnp.filemanagement.ims.document.domain.ImsFormTemplateService;
import com.hnp.filemanagement.ims.document.domain.ImsUserSignatureService;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * IMS workspace overview dashboard and unified task inbox (roadmap 8.15).
 */
@Controller
@RequestMapping("/ims")
public class ImsDashboardController {

    private final ImsFeatureGuard featureGuard;
    private final ImsAuditService auditService;
    private final ImsCapaService capaService;
    private final ImsControlledDocumentService documentService;
    private final ImsDocumentListService documentLists;
    private final ImsFormTemplateService templateService;
    private final ImsUserSignatureService signatureService;
    private final WorkTaskService workTaskService;
    private final ImsTaskOversight oversight;
    private final ImsIdentityPort identityPort;
    private final ImsExcelExportService excelExportService;

    public ImsDashboardController(ImsFeatureGuard featureGuard,
                                  ImsAuditService auditService,
                                  ImsCapaService capaService,
                                  ImsControlledDocumentService documentService,
                                  ImsDocumentListService documentLists,
                                  ImsFormTemplateService templateService,
                                  ImsUserSignatureService signatureService,
                                  WorkTaskService workTaskService,
                                  ImsTaskOversight oversight,
                                  ImsIdentityPort identityPort,
                                  ImsExcelExportService excelExportService) {
        this.featureGuard = featureGuard;
        this.auditService = auditService;
        this.capaService = capaService;
        this.documentService = documentService;
        this.documentLists = documentLists;
        this.templateService = templateService;
        this.signatureService = signatureService;
        this.workTaskService = workTaskService;
        this.oversight = oversight;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
    }

    @PreAuthorize("hasAuthority('IMS_INBOX_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/inbox/export.xlsx")
    public ResponseEntity<byte[]> exportInboxExcel(@RequestParam(name = "q", required = false) String q,
                                                   @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportInbox(principal.getId(), q),
                "ims-inbox.xlsx");
    }

    @PreAuthorize("hasAuthority('IMS_DASHBOARD_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String dashboard(@AuthenticationPrincipal UserDetailsImpl principal, Model model) {
        featureGuard.requireEnabled();
        int uid = principal.getId();
        List<WorkTaskDTO> myTasks = workTaskService.listInbox(uid);
        model.addAttribute("cases", capaService.page(uid, ImsCapaService.Filter.NONE, 1, 5));
        model.addAttribute("documents", documentLists.counts(uid, ImsDocumentListService.Filter.NONE));
        model.addAttribute("programmeCount", auditService.countProgrammes(uid));
        model.addAttribute("templateCount", templateService.countTemplates(uid));
        model.addAttribute("myOpenTasks", myTasks.stream().filter(t -> !t.status().isTerminal()).limit(8).toList());
        return "ims/dashboard.html";
    }

    @PreAuthorize("hasAuthority('IMS_INBOX_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/inbox")
    public String inbox(@RequestParam(name = "q", required = false) String q,
                        @RequestParam(name = "task", required = false) String task,
                        @RequestParam(name = "page", defaultValue = "1") int page,
                        @RequestParam(name = "size", defaultValue = "15") int size,
                        @AuthenticationPrincipal UserDetailsImpl principal,
                        Model model) {
        featureGuard.requireEnabled();
        int uid = principal.getId();
        // Exclude controlled-document workflow tasks from the generic CAPA/audit task list because
        // they are rendered in dedicated action sections above (prevents duplicate items in inbox).
        List<WorkTaskDTO> allTasks = task == null ? workTaskService.listInbox(uid).stream()
                .filter(t -> !ImsControlledDocumentService.DOCUMENT_TASK_KINDS.contains(t.kind()))
                .filter(t -> ImsPagination.matches(q, t.title(), t.description(), t.kind(), t.status().name()))
                .toList() : workTaskService.openInboxTask(uid, task);
        List<ImsControlledDocumentService.DocumentInboxItemDTO> docInboxItems =
                documentService.listDocumentInboxItemsForUser(uid).stream()
                        .filter(i -> ImsPagination.matches(q, i.documentCode(), i.documentTitle(), i.title(), i.description()))
                        .toList();
        List<ImsControlledDocumentService.PendingApprovalDTO> pendingApprovals = documentService.listPendingApprovalsForUser(uid).stream()
                .filter(a -> ImsPagination.matches(q, a.documentCode(), a.documentTitle(), a.roleLabel(), a.revisionLabel()))
                .toList();
        ImsPagination.PageSlice<WorkTaskDTO> taskSlice = ImsPagination.slice(allTasks, page, size);

        List<WorkTaskService.PendingExtension> waiting = workTaskService.pendingExtensions();
        model.addAttribute("tasks", taskSlice.items());
        model.addAttribute("extensionRequests", oversight.answerableBy(uid, waiting).stream()
                .filter(e -> ImsPagination.matches(q, e.task().title(), e.reason(), e.requestedByName())).toList());
        model.addAttribute("extensionOf", byTask(waiting));
        model.addAttribute("pageSlice", taskSlice);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("docInboxItems", docInboxItems);
        model.addAttribute("decisions", documentService.recentDecisions(uid));
        model.addAttribute("taskHistory", workTaskService.recentActions(uid));
        model.addAttribute("pendingDocApprovals", pendingApprovals);
        model.addAttribute("mySignature", signatureService.findByUserId(uid).orElse(null));
        model.addAttribute("currentUserId", uid);
        return "ims/inbox.html";
    }

    private static Map<Integer, WorkTaskService.PendingExtension> byTask(List<WorkTaskService.PendingExtension> waiting) {
        return waiting.stream().collect(Collectors.toMap(e -> e.task().id(), e -> e, (first, later) -> later));
    }

    /**
     * Live AJAX search over active users by personnel code, first/last name, or username — used by
     * approver pickers and delegation selectors across IMS forms.
     */
    @PreAuthorize("hasAuthority('IMS_INBOX_PAGE') || hasAuthority('IMS_DOCUMENT_MANAGE') || hasAuthority('IMS_DOCUMENT_PUBLISH') || hasAuthority('IMS_AUDIT_MANAGE') || hasAuthority('IMS_CAPA_MANAGE') || hasAuthority('IMS_COORDINATE') || hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @GetMapping("/users/search")
    @ResponseBody
    public List<Map<String, Object>> searchUsers(@RequestParam(name = "q", defaultValue = "") String q,
                                                 @RequestParam(name = "limit", defaultValue = "25") int limit) {
        featureGuard.requireEnabled();
        return identityPort.searchActiveUsers(q, limit).stream()
                .map(u -> Map.<String, Object>of(
                        "id", u.id(),
                        "username", u.username() != null ? u.username() : "",
                        "personelCode", u.personelCode() != null ? u.personelCode() : "",
                        "label", u.displayLabel()
                ))
                .toList();
    }
}

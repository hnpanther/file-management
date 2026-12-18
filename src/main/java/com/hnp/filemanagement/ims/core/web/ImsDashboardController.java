package com.hnp.filemanagement.ims.core.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.document.domain.ImsFormTemplateService;
import com.hnp.filemanagement.ims.document.domain.ImsUserSignatureService;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.List;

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
    private final ImsFormTemplateService templateService;
    private final ImsUserSignatureService signatureService;
    private final WorkTaskService workTaskService;
    private final NotificationService notificationService;
    private final ImsIdentityPort identityPort;

    public ImsDashboardController(ImsFeatureGuard featureGuard,
                                  ImsAuditService auditService,
                                  ImsCapaService capaService,
                                  ImsControlledDocumentService documentService,
                                  ImsFormTemplateService templateService,
                                  ImsUserSignatureService signatureService,
                                  WorkTaskService workTaskService,
                                  NotificationService notificationService,
                                  ImsIdentityPort identityPort) {
        this.featureGuard = featureGuard;
        this.auditService = auditService;
        this.capaService = capaService;
        this.documentService = documentService;
        this.templateService = templateService;
        this.signatureService = signatureService;
        this.workTaskService = workTaskService;
        this.notificationService = notificationService;
        this.identityPort = identityPort;
    }

    @PreAuthorize("hasAuthority('IMS_DASHBOARD_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String dashboard(@AuthenticationPrincipal UserDetailsImpl principal, Model model) {
        featureGuard.requireEnabled();
        int uid = principal.getId();
        List<ImsAuditService.ProgrammeDTO> programmes = auditService.listProgrammes(uid);
        List<ImsCapaService.ActionCaseDTO> cases = capaService.listVisible(uid);
        List<ImsControlledDocumentService.ControlledDocumentDTO> docs = documentService.listVisible(uid);
        List<ImsFormTemplateService.TemplateDTO> templates = templateService.listTemplates(uid);
        List<WorkTaskDTO> myTasks = workTaskService.listInbox(uid);

        model.addAttribute("programmeCount", programmes.size());
        model.addAttribute("openCapaCount", cases.stream().filter(c -> !"CLOSED".equals(c.status()) && !"NO_ACTION_REQUIRED".equals(c.status())).count());
        model.addAttribute("overdueCapaCount", cases.stream().filter(ImsCapaService.ActionCaseDTO::overdue).count());
        model.addAttribute("activeDocCount", docs.stream().filter(d -> "ACTIVE".equals(d.status())).count());
        model.addAttribute("totalDocCount", docs.size());
        model.addAttribute("templateCount", templates.size());
        model.addAttribute("myOpenTasks", myTasks.stream().filter(t -> !t.status().isTerminal()).limit(8).toList());
        model.addAttribute("unreadNotifications", notificationService.unreadCount(uid));
        model.addAttribute("recentCases", cases.stream().limit(5).toList());
        model.addAttribute("recentProgrammes", programmes.stream().limit(5).toList());
        return "ims/dashboard.html";
    }

    @PreAuthorize("hasAuthority('IMS_INBOX_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/inbox")
    public String inbox(@AuthenticationPrincipal UserDetailsImpl principal, Model model) {
        featureGuard.requireEnabled();
        int uid = principal.getId();
        model.addAttribute("tasks", workTaskService.listInbox(uid));
        model.addAttribute("pendingDocApprovals", documentService.listPendingApprovalsForUser(uid));
        model.addAttribute("mySignature", signatureService.findByUserId(uid).orElse(null));
        model.addAttribute("users", identityPort.listActiveUsers());
        model.addAttribute("currentUserId", uid);
        return "ims/inbox.html";
    }
}

package com.hnp.filemanagement.doccontrol.core.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.doccontrol.DocControlFeatureGuard;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlExcelExportService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentListService;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateService;
import com.hnp.filemanagement.doccontrol.document.domain.UserSignatureService;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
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

/**
 * The IMS dashboard, and the inbox of the document cycle: what waits for this person to check, approve or correct.
 */
@Controller
@RequestMapping("/document-control")
public class DocControlDashboardController {

    private final DocControlFeatureGuard featureGuard;
    private final ControlledDocumentService documentService;
    private final ControlledDocumentListService documentLists;
    private final WordTemplateService templateService;
    private final UserSignatureService signatureService;
    private final DocControlIdentityPort identityPort;
    private final DocControlExcelExportService excelExportService;

    public DocControlDashboardController(DocControlFeatureGuard featureGuard,
                                  ControlledDocumentService documentService,
                                  ControlledDocumentListService documentLists,
                                  WordTemplateService templateService,
                                  UserSignatureService signatureService,
                                  DocControlIdentityPort identityPort,
                                  DocControlExcelExportService excelExportService) {
        this.featureGuard = featureGuard;
        this.documentService = documentService;
        this.documentLists = documentLists;
        this.templateService = templateService;
        this.signatureService = signatureService;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_INBOX_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/inbox/export.xlsx")
    public ResponseEntity<byte[]> exportInboxExcel(@RequestParam(name = "q", required = false) String q,
                                                   @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportInbox(principal.getId(), q),
                "doc-control-inbox.xlsx");
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_DASHBOARD_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String dashboard(@AuthenticationPrincipal UserDetailsImpl principal, Model model) {
        featureGuard.requireEnabled();
        int uid = principal.getId();
        model.addAttribute("documents", documentLists.counts(uid, ControlledDocumentListService.Filter.NONE));
        model.addAttribute("templateCount", templateService.countTemplates(uid));
        model.addAttribute("approvals", documentService.listPendingApprovalsForUser(uid));
        model.addAttribute("documentTasks", documentService.listDocumentInboxItemsForUser(uid));
        return "document-control/dashboard.html";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_INBOX_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/inbox")
    public String inbox(@RequestParam(name = "q", required = false) String q,
                        @AuthenticationPrincipal UserDetailsImpl principal,
                        Model model) {
        featureGuard.requireEnabled();
        int uid = principal.getId();
        List<ControlledDocumentService.DocumentInboxItemDTO> docInboxItems =
                documentService.listDocumentInboxItemsForUser(uid).stream()
                        .filter(i -> DocControlPagination.matches(q, i.documentCode(), i.documentTitle(), i.title(), i.description()))
                        .toList();
        List<ControlledDocumentService.PendingApprovalDTO> pendingApprovals = documentService.listPendingApprovalsForUser(uid).stream()
                .filter(a -> DocControlPagination.matches(q, a.documentCode(), a.documentTitle(), a.roleLabel(), a.revisionLabel()))
                .toList();

        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("docInboxItems", docInboxItems);
        model.addAttribute("decisions", documentService.recentDecisions(uid));
        model.addAttribute("pendingDocApprovals", pendingApprovals);
        model.addAttribute("mySignature", signatureService.findByUserId(uid).orElse(null));
        model.addAttribute("currentUserId", uid);
        return "document-control/inbox.html";
    }

    /**
     * Live AJAX search over active users by personnel code, first/last name, or username — used by
     * approver pickers and delegation selectors across IMS forms.
     *
     * @param document the document an approver or an author is chosen for: only people cleared for its level are offered
     */
    @PreAuthorize("hasAuthority('DOC_CONTROL_INBOX_PAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_MANAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PUBLISH') || hasAuthority('DOC_CONTROL_COORDINATE') || hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @GetMapping("/users/search")
    @ResponseBody
    public List<Map<String, Object>> searchUsers(@RequestParam(name = "q", defaultValue = "") String q,
                                                 @RequestParam(name = "limit", defaultValue = "25") int limit,
                                                 @RequestParam(name = "document", required = false) String document,
                                                 @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return (document == null || document.isBlank() ? identityPort.searchActiveUsers(q, limit)
                : documentService.searchApprovers(document, q, limit, principal.getId())).stream()
                .map(u -> Map.<String, Object>of(
                        "id", u.id(),
                        "username", u.username() != null ? u.username() : "",
                        "personelCode", u.personelCode() != null ? u.personelCode() : "",
                        "label", u.displayLabel()
                ))
                .toList();
    }
}

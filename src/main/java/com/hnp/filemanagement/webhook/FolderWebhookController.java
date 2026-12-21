package com.hnp.filemanagement.webhook;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.report.access.domain.AccessReportService;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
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
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Folder-to-webhook file push administration and per-file retry controller (roadmap 13.20).
 */
@Controller
@RequestMapping("/settings/folder-webhooks")
public class FolderWebhookController {

    private static final String VIEW = "settings/folder-webhooks.html";
    private static final String HOME = "redirect:/settings/folder-webhooks";

    private final WebhookFilters filters;
    private final FolderWebhookService folderWebhookService;
    private final AccessReportService accessReportService;
    private final WebhookProperties webhookProperties;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public FolderWebhookController(WebhookFilters filters, FolderWebhookService folderWebhookService,
                                   AccessReportService accessReportService,
                                   WebhookProperties webhookProperties,
                                   GlobalGeneralLogging globalGeneralLogging,
                                   UiMessages messages) {
        this.filters = filters;
        this.folderWebhookService = folderWebhookService;
        this.accessReportService = accessReportService;
        this.webhookProperties = webhookProperties;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    // WEBHOOKS_PAGE
    @PreAuthorize("hasAuthority('WEBHOOKS_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(Model model) {
        globalGeneralLogging.detail("folder webhooks page");
        model.addAttribute("conditions", WebhookConditions.ANY);
        var roles = filters.roles();
        var units = filters.units();
        model.addAttribute("actorRoles", roles);
        model.addAttribute("actorUnits", units);
        model.addAttribute("actorRoleLabels", WebhookFilters.labels(roles));
        model.addAttribute("actorUnitLabels", WebhookFilters.labels(units));
        model.addAttribute("rules", folderWebhookService.listAllRules());
        model.addAttribute("folders", accessReportService.listFolderOptions().stream()
                .filter(f -> f.depth() > 0).toList());
        model.addAttribute("allowedHosts", webhookProperties.allowedHosts());
        return VIEW;
    }

    // WEBHOOKS_PAGE
    @PreAuthorize("hasAuthority('WEBHOOKS_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportExcel() {
        globalGeneralLogging.detail("export folder webhook rules excel");
        return ExcelWorkbookBuilder.toResponse(
                folderWebhookService.exportRulesExcel(), "folder-webhooks.xlsx");
    }

    // SAVE_WEBHOOK
    @PreAuthorize("hasAuthority('SAVE_WEBHOOK') || hasAuthority('ADMIN')")
    @PostMapping
    public String create(@AuthenticationPrincipal UserDetailsImpl principal,
                         @org.springframework.web.bind.annotation.ModelAttribute WebhookConditions conditions,
                         @RequestParam(value = "extensions", defaultValue = "") String extensions,
                         @RequestParam(value = "uploadKind", defaultValue = "ALL") FolderWebhookRule.UploadKind uploadKind,
                         @RequestParam("name") String name,
                         @RequestParam(value = "folderId", required = false) Integer folderId,
                         @RequestParam(value = "includeSubfolders", defaultValue = "false") boolean includeSubfolders,
                         @RequestParam("url") String url,
                         @RequestParam(value = "signingSecret", required = false) String signingSecret,
                         @RequestParam(value = "authHeaderName", required = false) String authHeaderName,
                         @RequestParam(value = "authHeaderValue", required = false) String authHeaderValue,
                         @RequestParam(value = "timeoutSeconds", required = false) Integer timeoutSeconds,
                         RedirectAttributes redirect) {
        globalGeneralLogging.detail("create folder webhook rule folderId=" + folderId + ", name=" + name);
        try {
            FolderWebhookService.RuleView created = folderWebhookService.createRule(
                    name, folderId, includeSubfolders, url, signingSecret,
                    authHeaderName, authHeaderValue, timeoutSeconds, principal.getId(),
                    extensions, uploadKind, conditions);
            redirect.addFlashAttribute("saved", messages.get("folderWebhook.created", created.name()));
        } catch (InvalidDataException e) {
            redirect.addFlashAttribute("refused", e.getMessageCode()
                    .map(code -> messages.get(code, e.getMessageArguments()))
                    .orElse(e.getMessage()));
        }
        return HOME;
    }

    // SAVE_WEBHOOK
    @PreAuthorize("hasAuthority('SAVE_WEBHOOK') || hasAuthority('ADMIN')")
    @PostMapping("/{id}/toggle")
    public String toggle(@AuthenticationPrincipal UserDetailsImpl principal,
                         @PathVariable("id") int id,
                         RedirectAttributes redirect) {
        globalGeneralLogging.detail("toggle folder webhook rule id=" + id);
        try {
            folderWebhookService.toggleRuleEnabled(id, principal.getId());
            redirect.addFlashAttribute("saved", messages.get("folderWebhook.updated"));
        } catch (ResourceNotFoundException e) {
            redirect.addFlashAttribute("refused", messages.get("folderWebhook.error.notFound"));
        }
        return HOME;
    }

    // DELETE_WEBHOOK
    @PreAuthorize("hasAuthority('DELETE_WEBHOOK') || hasAuthority('ADMIN')")
    @PostMapping("/{id}/delete")
    public String delete(@AuthenticationPrincipal UserDetailsImpl principal,
                         @PathVariable("id") int id,
                         RedirectAttributes redirect) {
        globalGeneralLogging.detail("delete folder webhook rule id=" + id);
        try {
            folderWebhookService.deleteRule(id, principal.getId());
            redirect.addFlashAttribute("saved", messages.get("folderWebhook.deleted"));
        } catch (ResourceNotFoundException e) {
            redirect.addFlashAttribute("refused", messages.get("folderWebhook.error.notFound"));
        }
        return HOME;
    }

    // SAVE_NEW_FILE / SAVE_WEBHOOK (plus service-layer folder WRITE check)
    @PreAuthorize("hasAuthority('SAVE_NEW_FILE') || hasAuthority('SAVE_WEBHOOK') || hasAuthority('ADMIN')")
    @PostMapping("/files/{fileInfoId}/responses/{responseId}/retry")
    public String retryResponse(@AuthenticationPrincipal UserDetailsImpl principal,
                                @PathVariable("fileInfoId") int fileInfoId,
                                @PathVariable("responseId") int responseId,
                                RedirectAttributes redirect) {
        globalGeneralLogging.detail("retry folder webhook response fileInfoId=" + fileInfoId + ", responseId=" + responseId);
        try {
            folderWebhookService.retryResponse(fileInfoId, responseId, principal.getId());
            redirect.addFlashAttribute("webhookMessage", messages.get("folderWebhook.retried"));
        } catch (InvalidDataException e) {
            redirect.addFlashAttribute("webhookError", messages.get("folderWebhook.error.retry"));
        } catch (ResourceNotFoundException e) {
            redirect.addFlashAttribute("webhookError", messages.get("folderWebhook.error.notFound"));
        }
        return "redirect:/files/file-info/" + fileInfoId + "#webhook-responses-title";
    }
}

package com.hnp.filemanagement.doccontrol.document.web;

import com.hnp.filemanagement.doccontrol.DocControlFeatureGuard;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentTypeService;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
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

import java.util.ArrayList;
import java.util.List;

/**
 * Manages configurable document types and their default approval routes (roadmap 8.26 step 2).
 */
@Controller
@RequestMapping("/document-control/settings/document-types")
public class DocumentTypeController {

    private final DocControlFeatureGuard featureGuard;
    private final ControlledDocumentTypeService documentTypeService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public DocumentTypeController(DocControlFeatureGuard featureGuard,
                                  ControlledDocumentTypeService documentTypeService,
                                  GlobalGeneralLogging globalGeneralLogging,
                                  UiMessages messages) {
        this.featureGuard = featureGuard;
        this.documentTypeService = documentTypeService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('DOC_CONTROL_COORDINATE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(@AuthenticationPrincipal UserDetailsImpl principal, Model model) {
        featureGuard.requireEnabled();
        model.addAttribute("documentTypes", documentTypeService.listAll());
        return "document-control/settings-document-types.html";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('DOC_CONTROL_COORDINATE') || hasAuthority('ADMIN')")
    @PostMapping
    public String create(@RequestParam("codePrefix") String codePrefix,
                         @RequestParam("title") String title,
                         @RequestParam(name = "reviewPeriodMonths", defaultValue = "12") int reviewPeriodMonths,
                         @RequestParam(name = "defaultApprovalMode", defaultValue = "SEQUENTIAL") String defaultApprovalMode,
                         @RequestParam(name = "approverUserIds", required = false) List<Integer> approverUserIds,
                         @RequestParam(name = "approverRoles", required = false) List<String> approverRoles,
                         @RequestParam(name = "approverStages", required = false) List<Integer> approverStages,
                         @RequestParam(name = "approverStageRules", required = false) List<String> approverStageRules,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create controlled document type prefix=" + codePrefix);
        try {
            var created = documentTypeService.create(codePrefix, title, reviewPeriodMonths, defaultApprovalMode,
                    parseRoute(approverUserIds, approverRoles, approverStages, approverStageRules), principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.docTypes.flash.created", created.title()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/settings/document-types";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('DOC_CONTROL_COORDINATE') || hasAuthority('ADMIN')")
    @PostMapping("/{id}")
    public String update(@PathVariable("id") int id,
                         @RequestParam("codePrefix") String codePrefix,
                         @RequestParam("title") String title,
                         @RequestParam(name = "reviewPeriodMonths", defaultValue = "12") int reviewPeriodMonths,
                         @RequestParam(name = "defaultApprovalMode", defaultValue = "SEQUENTIAL") String defaultApprovalMode,
                         @RequestParam(name = "approverUserIds", required = false) List<Integer> approverUserIds,
                         @RequestParam(name = "approverRoles", required = false) List<String> approverRoles,
                         @RequestParam(name = "approverStages", required = false) List<Integer> approverStages,
                         @RequestParam(name = "approverStageRules", required = false) List<String> approverStageRules,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("update controlled document type id=" + id);
        try {
            var updated = documentTypeService.update(id, codePrefix, title, reviewPeriodMonths, defaultApprovalMode,
                    parseRoute(approverUserIds, approverRoles, approverStages, approverStageRules), principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.docTypes.flash.updated", updated.title()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/settings/document-types";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('DOC_CONTROL_COORDINATE') || hasAuthority('ADMIN')")
    @PostMapping("/{id}/toggle")
    public String toggle(@PathVariable("id") int id,
                         @RequestParam("active") boolean active,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("toggle controlled document type id=" + id + " active=" + active);
        try {
            var updated = documentTypeService.setActive(id, active, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get(
                    active ? "docControl.docTypes.flash.activated" : "docControl.docTypes.flash.deactivated",
                    updated.title()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/settings/document-types";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('DOC_CONTROL_COORDINATE') || hasAuthority('ADMIN')")
    @PostMapping("/{id}/delete")
    public String delete(@PathVariable("id") int id,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("delete controlled document type id=" + id);
        try {
            documentTypeService.delete(id, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.docTypes.flash.deleted"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/settings/document-types";
    }

    private static List<ControlledDocumentTypeService.RouteStepSpec> parseRoute(
            List<Integer> userIds, List<String> roles, List<Integer> stages, List<String> rules) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        List<ControlledDocumentTypeService.RouteStepSpec> specs = new ArrayList<>();
        for (int i = 0; i < userIds.size(); i++) {
            Integer uid = userIds.get(i);
            if (uid == null || uid <= 0) {
                continue;
            }
            String role = (roles != null && i < roles.size()) ? roles.get(i) : null;
            int stage = (stages != null && i < stages.size() && stages.get(i) != null) ? stages.get(i) : (i + 1);
            String rule = (rules != null && i < rules.size()) ? rules.get(i) : "ALL";
            specs.add(new ControlledDocumentTypeService.RouteStepSpec(stage, rule, role, uid));
        }
        return specs;
    }
}

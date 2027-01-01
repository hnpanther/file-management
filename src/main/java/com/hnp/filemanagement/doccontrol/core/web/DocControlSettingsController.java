package com.hnp.filemanagement.doccontrol.core.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.doccontrol.DocControlFeatureGuard;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlExcelExportService;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.doccontrol.document.domain.UserSignatureService;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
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

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * IMS foundational administration: organizational units, unit supervisors & members, role unit
 * grants, and the admin-only user signature registry.
 */
@Controller
@RequestMapping("/document-control/settings")
@PreAuthorize("hasAuthority('DOC_CONTROL_COORDINATE') || hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
public class DocControlSettingsController {

    private final DocControlFeatureGuard featureGuard;
    private final OrgUnitService orgUnitService;
    private final UserSignatureService signatureService;
    private final DocControlIdentityPort identityPort;
    private final DocControlExcelExportService excelExportService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public DocControlSettingsController(DocControlFeatureGuard featureGuard,
                                 OrgUnitService orgUnitService,
                                 UserSignatureService signatureService,
                                 DocControlIdentityPort identityPort,
                                 DocControlExcelExportService excelExportService,
                                 GlobalGeneralLogging globalGeneralLogging,
                                 UiMessages messages) {
        this.featureGuard = featureGuard;
        this.orgUnitService = orgUnitService;
        this.signatureService = signatureService;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @GetMapping("/org-units/export.xlsx")
    public ResponseEntity<byte[]> exportOrgUnitsExcel(@RequestParam(name = "q", required = false) String q) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(excelExportService.exportOrgUnits(q), "org-units.xlsx");
    }

    @GetMapping("/org-units")
    public String orgUnits(@RequestParam(name = "q", required = false) String q,
                           @RequestParam(name = "page", defaultValue = "1") int page,
                           @RequestParam(name = "size", defaultValue = "15") int size,
                           @AuthenticationPrincipal UserDetailsImpl principal,
                           Model model) {
        featureGuard.requireEnabled();
        List<OrgUnitService.OrgUnitDetailDTO> allUnits = orgUnitService.listAllWithMembers();
        List<OrgUnitService.OrgUnitDetailDTO> filtered = allUnits.stream()
                .filter(u -> DocControlPagination.matches(q, u.code(), u.name(), u.supervisorName()))
                .toList();
        DocControlPagination.PageSlice<OrgUnitService.OrgUnitDetailDTO> slice = DocControlPagination.slice(filtered, page, size);
        List<DocControlIdentityPort.UserSummary> users = identityPort.listActiveUsers();
        Map<Integer, UserSignatureService.SignatureDTO> sigMap = signatureService.listAll().stream()
                .collect(Collectors.toMap(UserSignatureService.SignatureDTO::userId, Function.identity(), (a, b) -> a));

        model.addAttribute("units", slice.items());
        model.addAttribute("allUnits", allUnits);
        model.addAttribute("pageSlice", slice);
        model.addAttribute("q", q == null ? "" : q);
        if (identityPort.hasAuthority(principal.getId(), "DOC_CONTROL_SETTINGS_MANAGE")) {
            model.addAttribute("grants", orgUnitService.listGrants());
            model.addAttribute("roles", identityPort.listRoles());
        }
        model.addAttribute("users", users);
        model.addAttribute("signatureMap", sigMap);
        model.addAttribute("isAdmin", identityPort.isAdmin(principal.getId()));
        return "document-control/settings-org-units.html";
    }

    @PostMapping("/org-units")
    public String createUnit(@RequestParam("code") String code,
                             @RequestParam("name") String name,
                             @RequestParam(name = "parentId", required = false) Integer parentId,
                             @RequestParam(name = "supervisorUserId", required = false) Integer supervisorUserId,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create org unit code=" + code);
        try {
            orgUnitService.create(code, name, parentId, supervisorUserId, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.orgUnit.created"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/settings/org-units";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/{id}/toggle")
    public String toggleUnit(@PathVariable("id") int id,
                             @RequestParam("name") String name,
                             @RequestParam("active") boolean active,
                             @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("toggle org unit id=" + id + " active=" + active);
        orgUnitService.update(id, name, active, principal.getId());
        return "redirect:/document-control/settings/org-units";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/{id}/supervisor")
    public String updateSupervisor(@PathVariable("id") int id,
                                   @RequestParam("name") String name,
                                   @RequestParam(name = "supervisorUserId", required = false) Integer supervisorUserId,
                                   @RequestParam(name = "active", defaultValue = "true") boolean active,
                                   @AuthenticationPrincipal UserDetailsImpl principal,
                                   RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("update org unit supervisor id=" + id + " supervisor=" + supervisorUserId);
        try {
            orgUnitService.update(id, name, supervisorUserId, active, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.orgUnit.updated"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/settings/org-units";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/{id}/clear-supervisor")
    public String clearSupervisor(@PathVariable("id") int id,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("clear org unit supervisor id=" + id);
        try {
            orgUnitService.clearSupervisor(id, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.orgUnit.supervisorRemoved"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/document-control/settings/org-units";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/assign-user")
    public String assignUser(@RequestParam("userId") int userId,
                             @RequestParam(name = "orgUnitId", required = false) Integer orgUnitId,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("assign userId=" + userId + " to orgUnitId=" + orgUnitId);
        orgUnitService.assignUserToUnit(userId, orgUnitId, principal.getId());
        flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.orgUnit.userAssigned"));
        return "redirect:/document-control/settings/org-units";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/remove-user")
    public String removeUserFromUnit(@RequestParam("userId") int userId,
                                     @AuthenticationPrincipal UserDetailsImpl principal,
                                     RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("remove userId=" + userId + " from org unit");
        orgUnitService.assignUserToUnit(userId, null, principal.getId());
        flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.orgUnit.userRemoved"));
        return "redirect:/document-control/settings/org-units";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/grants")
    public String addGrant(@RequestParam("roleId") int roleId,
                           @RequestParam("orgUnitId") int orgUnitId,
                           @RequestParam(name = "includeBelow", defaultValue = "true") boolean includeBelow,
                           @RequestParam("verb") String verb,
                           @AuthenticationPrincipal UserDetailsImpl principal,
                           RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("add IMS unit grant roleId=" + roleId + " orgUnitId=" + orgUnitId);
        orgUnitService.addGrant(roleId, orgUnitId, includeBelow, verb, principal.getId());
        flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.orgUnit.grantAdded"));
        return "redirect:/document-control/settings/org-units";
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/grants/{grantId}/delete")
    public String removeGrant(@PathVariable("grantId") int grantId,
                              @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("remove IMS unit grant id=" + grantId);
        orgUnitService.removeGrant(grantId, principal.getId());
        return "redirect:/document-control/settings/org-units";
    }

}

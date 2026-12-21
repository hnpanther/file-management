package com.hnp.filemanagement.ims.core.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.core.domain.ImsCalendarService;
import com.hnp.filemanagement.ims.core.domain.ImsExcelExportService;
import com.hnp.filemanagement.ims.core.domain.ImsStandardService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.domain.ImsUserSignatureService;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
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

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * IMS foundational administration: organizational units, unit supervisors & members, role unit
 * grants, admin-only user signature registry, standards/editions/clauses, lookups, and Jalali holidays.
 */
@Controller
@RequestMapping("/ims/settings")
@PreAuthorize("hasAuthority('IMS_COORDINATE') || hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
public class ImsSettingsController {

    private final ImsFeatureGuard featureGuard;
    private final OrgUnitService orgUnitService;
    private final ImsStandardService standardService;
    private final ImsCalendarService calendarService;
    private final ImsUserSignatureService signatureService;
    private final ImsIdentityPort identityPort;
    private final ImsExcelExportService excelExportService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public ImsSettingsController(ImsFeatureGuard featureGuard,
                                 OrgUnitService orgUnitService,
                                 ImsStandardService standardService,
                                 ImsCalendarService calendarService,
                                 ImsUserSignatureService signatureService,
                                 ImsIdentityPort identityPort,
                                 ImsExcelExportService excelExportService,
                                 GlobalGeneralLogging globalGeneralLogging,
                                 UiMessages messages) {
        this.featureGuard = featureGuard;
        this.orgUnitService = orgUnitService;
        this.standardService = standardService;
        this.calendarService = calendarService;
        this.signatureService = signatureService;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @GetMapping("/org-units/export.xlsx")
    public ResponseEntity<byte[]> exportOrgUnitsExcel(@RequestParam(name = "q", required = false) String q) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(excelExportService.exportOrgUnits(q), "ims-org-units.xlsx");
    }

    @GetMapping("/standards/export.xlsx")
    public ResponseEntity<byte[]> exportStandardsExcel(@RequestParam(name = "q", required = false) String q) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(excelExportService.exportStandards(q), "ims-standards.xlsx");
    }

    @GetMapping("/lookups/export.xlsx")
    public ResponseEntity<byte[]> exportLookupsExcel(@RequestParam(name = "q", required = false) String q) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(excelExportService.exportLookupsAndHolidays(q), "ims-lookups-calendar.xlsx");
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
                .filter(u -> ImsPagination.matches(q, u.code(), u.name(), u.supervisorName()))
                .toList();
        ImsPagination.PageSlice<OrgUnitService.OrgUnitDetailDTO> slice = ImsPagination.slice(filtered, page, size);
        List<ImsIdentityPort.UserSummary> users = identityPort.listActiveUsers();
        Map<Integer, ImsUserSignatureService.SignatureDTO> sigMap = signatureService.listAll().stream()
                .collect(Collectors.toMap(ImsUserSignatureService.SignatureDTO::userId, Function.identity(), (a, b) -> a));

        model.addAttribute("units", slice.items());
        model.addAttribute("allUnits", allUnits);
        model.addAttribute("pageSlice", slice);
        model.addAttribute("q", q == null ? "" : q);
        if (identityPort.hasAuthority(principal.getId(), "IMS_SETTINGS_MANAGE")) {
            model.addAttribute("grants", orgUnitService.listGrants());
            model.addAttribute("roles", identityPort.listRoles());
        }
        model.addAttribute("users", users);
        model.addAttribute("signatureMap", sigMap);
        model.addAttribute("isAdmin", identityPort.isAdmin(principal.getId()));
        return "ims/settings-org-units.html";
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
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.orgUnit.created"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/settings/org-units";
    }

    @PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/{id}/toggle")
    public String toggleUnit(@PathVariable("id") int id,
                             @RequestParam("name") String name,
                             @RequestParam("active") boolean active,
                             @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("toggle org unit id=" + id + " active=" + active);
        orgUnitService.update(id, name, active, principal.getId());
        return "redirect:/ims/settings/org-units";
    }

    @PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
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
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.orgUnit.updated"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/settings/org-units";
    }

    @PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/{id}/clear-supervisor")
    public String clearSupervisor(@PathVariable("id") int id,
                                  @AuthenticationPrincipal UserDetailsImpl principal,
                                  RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("clear org unit supervisor id=" + id);
        try {
            orgUnitService.clearSupervisor(id, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.orgUnit.supervisorRemoved"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/settings/org-units";
    }

    @PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/assign-user")
    public String assignUser(@RequestParam("userId") int userId,
                             @RequestParam(name = "orgUnitId", required = false) Integer orgUnitId,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("assign userId=" + userId + " to orgUnitId=" + orgUnitId);
        orgUnitService.assignUserToUnit(userId, orgUnitId, principal.getId());
        flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.orgUnit.userAssigned"));
        return "redirect:/ims/settings/org-units";
    }

    @PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/remove-user")
    public String removeUserFromUnit(@RequestParam("userId") int userId,
                                     @AuthenticationPrincipal UserDetailsImpl principal,
                                     RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("remove userId=" + userId + " from org unit");
        orgUnitService.assignUserToUnit(userId, null, principal.getId());
        flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.orgUnit.userRemoved"));
        return "redirect:/ims/settings/org-units";
    }

    @PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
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
        flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.orgUnit.grantAdded"));
        return "redirect:/ims/settings/org-units";
    }

    @PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/org-units/grants/{grantId}/delete")
    public String removeGrant(@PathVariable("grantId") int grantId,
                              @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("remove IMS unit grant id=" + grantId);
        orgUnitService.removeGrant(grantId, principal.getId());
        return "redirect:/ims/settings/org-units";
    }

    @GetMapping("/standards")
    public String standards(@RequestParam(name = "q", required = false) String q,
                            @RequestParam(name = "page", defaultValue = "1") int page,
                            @RequestParam(name = "size", defaultValue = "20") int size,
                            Model model) {
        featureGuard.requireEnabled();
        var filteredClauses = standardService.listClauses(null).stream()
                .filter(c -> ImsPagination.matches(q, c.code(), c.title(), c.description()))
                .toList();
        var clauseSlice = ImsPagination.slice(filteredClauses, page, size);
        model.addAttribute("standards", standardService.listStandards());
        model.addAttribute("editions", standardService.listEditions());
        model.addAttribute("clauses", clauseSlice.items());
        model.addAttribute("pageSlice", clauseSlice);
        model.addAttribute("q", q == null ? "" : q);
        return "ims/settings-standards.html";
    }

    @PostMapping("/standards")
    public String createStandard(@RequestParam("code") String code,
                                 @RequestParam("title") String title,
                                 @RequestParam(name = "description", required = false) String description,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create IMS standard code=" + code);
        try {
            standardService.createStandard(code, title, description, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.standard.created"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/settings/standards";
    }

    @PostMapping("/standards/editions")
    public String createEdition(@RequestParam("standardId") int standardId,
                                @RequestParam("editionCode") String editionCode,
                                @RequestParam("title") String title,
                                @AuthenticationPrincipal UserDetailsImpl principal,
                                RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create IMS edition standardId=" + standardId + " edition=" + editionCode);
        try {
            standardService.createEdition(standardId, editionCode, title, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.edition.created"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/settings/standards";
    }

    @PostMapping("/standards/clauses")
    public String createClause(@RequestParam("editionId") int editionId,
                               @RequestParam("code") String code,
                               @RequestParam("title") String title,
                               @RequestParam(name = "description", required = false) String description,
                               @AuthenticationPrincipal UserDetailsImpl principal,
                               RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create IMS clause editionId=" + editionId + " code=" + code);
        try {
            standardService.createClause(editionId, code, title, description, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.clause.created"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/settings/standards";
    }

    @GetMapping("/lookups")
    public String lookups(@RequestParam(name = "q", required = false) String q,
                          @RequestParam(name = "page", defaultValue = "1") int page,
                          @RequestParam(name = "size", defaultValue = "20") int size,
                          Model model) {
        featureGuard.requireEnabled();
        var filtered = calendarService.listAllLookups().stream()
                .filter(l -> ImsPagination.matches(q, l.category(), l.stableKey(), l.labelFa(), l.labelEn()))
                .toList();
        var slice = ImsPagination.slice(filtered, page, size);
        model.addAttribute("lookups", slice.items());
        model.addAttribute("pageSlice", slice);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("holidays", calendarService.listHolidays());
        return "ims/settings-lookups.html";
    }

    @PostMapping("/lookups")
    public String createLookup(@RequestParam("category") String category,
                               @RequestParam("stableKey") String stableKey,
                               @RequestParam("labelFa") String labelFa,
                               @RequestParam(name = "labelEn", required = false) String labelEn,
                               @RequestParam(name = "sortOrder", defaultValue = "0") int sortOrder,
                               @AuthenticationPrincipal UserDetailsImpl principal,
                               RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create IMS lookup " + category + "/" + stableKey);
        try {
            calendarService.createLookup(category, stableKey, labelFa, labelEn, sortOrder, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.lookup.created"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/settings/lookups";
    }

    @PostMapping("/holidays")
    public String addHoliday(@RequestParam("holidayDate") String holidayDate,
                             @RequestParam("title") String title,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("add IMS holiday date=" + holidayDate);
        try {
            calendarService.addHoliday(LocalDate.parse(holidayDate), title, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.holiday.created"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/settings/lookups";
    }

    @PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/holidays/{id}/delete")
    public String deleteHoliday(@PathVariable("id") int id,
                                @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("delete IMS holiday id=" + id);
        calendarService.deleteHoliday(id, principal.getId());
        return "redirect:/ims/settings/lookups";
    }
}

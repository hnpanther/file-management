package com.hnp.filemanagement.ims.core.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.core.domain.ImsCalendarService;
import com.hnp.filemanagement.ims.core.domain.ImsStandardService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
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
 * IMS foundational administration: organizational units, role unit grants, standards/editions/clauses,
 * basic data lookups, and Jalali work calendar holidays (roadmap 8.14 & 8.15).
 */
@Controller
@RequestMapping("/ims/settings")
@PreAuthorize("hasAuthority('IMS_SETTINGS_MANAGE') || hasAuthority('ADMIN')")
public class ImsSettingsController {

    private final ImsFeatureGuard featureGuard;
    private final OrgUnitService orgUnitService;
    private final ImsStandardService standardService;
    private final ImsCalendarService calendarService;
    private final ImsIdentityPort identityPort;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public ImsSettingsController(ImsFeatureGuard featureGuard,
                                 OrgUnitService orgUnitService,
                                 ImsStandardService standardService,
                                 ImsCalendarService calendarService,
                                 ImsIdentityPort identityPort,
                                 GlobalGeneralLogging globalGeneralLogging,
                                 UiMessages messages) {
        this.featureGuard = featureGuard;
        this.orgUnitService = orgUnitService;
        this.standardService = standardService;
        this.calendarService = calendarService;
        this.identityPort = identityPort;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @GetMapping("/org-units")
    public String orgUnits(Model model) {
        featureGuard.requireEnabled();
        model.addAttribute("units", orgUnitService.listAll());
        model.addAttribute("grants", orgUnitService.listGrants());
        model.addAttribute("users", identityPort.listActiveUsers());
        model.addAttribute("roles", identityPort.listRoles());
        return "ims/settings-org-units.html";
    }

    @PostMapping("/org-units")
    public String createUnit(@RequestParam("code") String code,
                             @RequestParam("name") String name,
                             @RequestParam(name = "parentId", required = false) Integer parentId,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create org unit code=" + code);
        try {
            orgUnitService.create(code, name, parentId, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.orgUnit.created"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/settings/org-units";
    }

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

    @PostMapping("/org-units/grants/{grantId}/delete")
    public String removeGrant(@PathVariable("grantId") int grantId,
                              @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("remove IMS unit grant id=" + grantId);
        orgUnitService.removeGrant(grantId, principal.getId());
        return "redirect:/ims/settings/org-units";
    }

    @GetMapping("/standards")
    public String standards(Model model) {
        featureGuard.requireEnabled();
        model.addAttribute("standards", standardService.listStandards());
        model.addAttribute("editions", standardService.listEditions());
        model.addAttribute("clauses", standardService.listClauses(null));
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
            flash.addFlashAttribute("imsError", e.getMessage());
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
            flash.addFlashAttribute("imsError", e.getMessage());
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
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/settings/standards";
    }

    @GetMapping("/lookups")
    public String lookups(Model model) {
        featureGuard.requireEnabled();
        model.addAttribute("lookups", calendarService.listAllLookups());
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
            flash.addFlashAttribute("imsError", e.getMessage());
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
            flash.addFlashAttribute("imsError", e.getMessage());
        }
        return "redirect:/ims/settings/lookups";
    }

    @PostMapping("/holidays/{id}/delete")
    public String deleteHoliday(@PathVariable("id") int id,
                                @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("delete IMS holiday id=" + id);
        calendarService.deleteHoliday(id, principal.getId());
        return "redirect:/ims/settings/lookups";
    }
}

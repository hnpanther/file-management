package com.hnp.filemanagement.report.access.web;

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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Locale;

/**
 * Access Report web controller (roadmap 13.7, ISO 27001 A.5.15–A.5.18).
 *
 * <p>Serves the five access questions, security findings, periodic review sign-off, and
 * privacy-safe Excel export under {@code /settings/access}.
 */
@Controller
@RequestMapping("/settings/access")
public class AccessReportController {

    private static final String VIEW = "settings/access-report.html";

    private final AccessReportService accessReportService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public AccessReportController(AccessReportService accessReportService,
                                  GlobalGeneralLogging globalGeneralLogging,
                                  UiMessages messages) {
        this.accessReportService = accessReportService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    // ACCESS_REPORT_PAGE
    @PreAuthorize("hasAuthority('ACCESS_REPORT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String view(@AuthenticationPrincipal UserDetailsImpl principal,
                       @RequestParam(value = "tab", required = false) String tab,
                       @RequestParam(value = "folderId", required = false) Integer folderId,
                       @RequestParam(value = "userId", required = false) Integer userId,
                       @RequestParam(value = "roleId", required = false) Integer roleId,
                       @RequestParam(value = "apiKeyId", required = false) Integer apiKeyId,
                       @RequestParam(value = "page", defaultValue = "0") int page,
                       @RequestParam(value = "sharePage", defaultValue = "0") int sharePage,
                       @RequestParam(value = "inactiveDays", defaultValue = "90") int inactiveDays,
                       @RequestParam(value = "reviewMaxDays", defaultValue = "90") int reviewMaxDays,
                       Model model) {
        String activeTab = normalizeTab(tab, folderId, userId, roleId, apiKeyId);
        Integer subjectId = subjectIdFor(activeTab, folderId, userId, roleId, apiKeyId);
        globalGeneralLogging.detail("access report view tab=" + activeTab + ", subjectId=" + subjectId);
        accessReportService.recordAccessReportView(activeTab, subjectId, false, principal.getId());

        model.addAttribute("activeTab", activeTab);
        model.addAttribute("enforced", accessReportService.isFolderAccessEnforced());
        model.addAttribute("folders", accessReportService.listFolderOptions());
        model.addAttribute("users", accessReportService.listUserOptions());
        model.addAttribute("roles", accessReportService.listRoleOptions());
        model.addAttribute("apiKeys", accessReportService.listApiKeyOptions());
        model.addAttribute("selectedFolderId", folderId);
        model.addAttribute("selectedUserId", userId);
        model.addAttribute("selectedRoleId", roleId);
        model.addAttribute("selectedApiKeyId", apiKeyId);
        model.addAttribute("inactiveDays", Math.clamp(inactiveDays, 1, 3650));
        model.addAttribute("reviewMaxDays", Math.clamp(reviewMaxDays, 1, 3650));

        try {
            switch (activeTab) {
                case "folder" -> {
                    if (folderId != null) {
                        model.addAttribute("folderReport",
                                accessReportService.whoReachesFolder(folderId, page, AccessReportService.DEFAULT_PAGE_SIZE));
                    }
                }
                case "user" -> {
                    if (userId != null) {
                        model.addAttribute("personReport", accessReportService.whatPersonReaches(userId));
                    }
                }
                case "role" -> {
                    if (roleId != null) {
                        model.addAttribute("roleReport",
                                accessReportService.whatRoleGrants(roleId, page, AccessReportService.DEFAULT_PAGE_SIZE));
                    }
                }
                case "key" -> {
                    if (apiKeyId != null) {
                        model.addAttribute("apiKeyReport", accessReportService.whatApiKeyReaches(apiKeyId));
                    }
                }
                case "open" -> model.addAttribute("openReport",
                        accessReportService.openOutsideFolderAccess(page, sharePage, AccessReportService.DEFAULT_PAGE_SIZE));
                default -> model.addAttribute("findingsReport",
                        accessReportService.findings(inactiveDays, reviewMaxDays));
            }
        } catch (ResourceNotFoundException e) {
            model.addAttribute("errorMessage", messages.get("accessReport.review.invalidSubject"));
        }
        return VIEW;
    }

    // ACCESS_REPORT_REVIEW
    @PreAuthorize("hasAuthority('ACCESS_REPORT_REVIEW') || hasAuthority('ADMIN')")
    @PostMapping("/reviews")
    public String recordReview(@AuthenticationPrincipal UserDetailsImpl principal,
                               @RequestParam("subjectKind") String subjectKind,
                               @RequestParam(value = "subjectId", required = false) Integer subjectId,
                               @RequestParam(value = "note", required = false) String note,
                               @RequestParam(value = "returnTab", defaultValue = "findings") String returnTab,
                               RedirectAttributes redirect) {
        globalGeneralLogging.detail("record access review kind=" + subjectKind + ", subjectId=" + subjectId);
        try {
            accessReportService.recordReview(subjectKind, subjectId, note, principal.getId());
            redirect.addFlashAttribute("saved", messages.get("accessReport.review.saved"));
        } catch (InvalidDataException | ResourceNotFoundException e) {
            redirect.addFlashAttribute("refused", messages.get("accessReport.review.invalidSubject"));
        }
        return redirectBack(returnTab, subjectId);
    }

    // ACCESS_REPORT_PAGE
    @PreAuthorize("hasAuthority('ACCESS_REPORT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportExcel(@AuthenticationPrincipal UserDetailsImpl principal,
                                              @RequestParam(value = "tab", defaultValue = "findings") String tab,
                                              @RequestParam(value = "folderId", required = false) Integer folderId,
                                              @RequestParam(value = "userId", required = false) Integer userId,
                                              @RequestParam(value = "roleId", required = false) Integer roleId,
                                              @RequestParam(value = "apiKeyId", required = false) Integer apiKeyId,
                                              @RequestParam(value = "inactiveDays", defaultValue = "90") int inactiveDays,
                                              @RequestParam(value = "reviewMaxDays", defaultValue = "90") int reviewMaxDays) {
        String activeTab = normalizeTab(tab, folderId, userId, roleId, apiKeyId);
        Integer subjectId = subjectIdFor(activeTab, folderId, userId, roleId, apiKeyId);
        globalGeneralLogging.detail("export access report excel tab=" + activeTab + ", subjectId=" + subjectId);
        accessReportService.recordAccessReportView(activeTab, subjectId, true, principal.getId());
        byte[] bytes = accessReportService.exportExcel(
                activeTab, folderId, userId, roleId, apiKeyId, inactiveDays, reviewMaxDays);
        return ExcelWorkbookBuilder.toResponse(bytes, "access-report-" + activeTab + ".xlsx");
    }

    private static String normalizeTab(String tab, Integer folderId, Integer userId, Integer roleId, Integer apiKeyId) {
        if (tab != null && !tab.isBlank()) {
            String t = tab.strip().toLowerCase(Locale.ROOT);
            if (t.equals("findings") || t.equals("folder") || t.equals("user")
                    || t.equals("role") || t.equals("key") || t.equals("open")) {
                return t;
            }
        }
        if (folderId != null) return "folder";
        if (userId != null) return "user";
        if (roleId != null) return "role";
        if (apiKeyId != null) return "key";
        return "findings";
    }

    private static Integer subjectIdFor(String tab, Integer folderId, Integer userId, Integer roleId, Integer apiKeyId) {
        return switch (tab) {
            case "folder" -> folderId;
            case "user" -> userId;
            case "role" -> roleId;
            case "key" -> apiKeyId;
            default -> null;
        };
    }

    private static String redirectBack(String tab, Integer subjectId) {
        String t = tab == null ? "findings" : tab.strip().toLowerCase(Locale.ROOT);
        if (subjectId == null) {
            return "redirect:/settings/access?tab=" + t;
        }
        return switch (t) {
            case "folder" -> "redirect:/settings/access?tab=folder&folderId=" + subjectId;
            case "user" -> "redirect:/settings/access?tab=user&userId=" + subjectId;
            case "role" -> "redirect:/settings/access?tab=role&roleId=" + subjectId;
            case "key" -> "redirect:/settings/access?tab=key&apiKeyId=" + subjectId;
            default -> "redirect:/settings/access?tab=findings";
        };
    }
}

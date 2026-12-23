package com.hnp.filemanagement.ims.document.web;

import com.hnp.filemanagement.ims.document.domain.ImsDocumentListService;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentOrder;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.core.domain.ImsExcelExportService;
import com.hnp.filemanagement.ims.core.web.ImsPagination;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;


/**
 * Dedicated library of Approved / Effective IMS controlled documents so every organizational unit
 * member can quickly browse, search, and download their unit's active procedures, work instructions,
 * forms, and standards.
 */
@Controller
@RequestMapping("/ims/approved-documents")
public class ImsApprovedDocumentsController {

    private final ImsFeatureGuard featureGuard;
    private final ImsControlledDocumentService documentService;
    private final ImsDocumentListService documentLists;
    private final ImsIdentityPort identityPort;
    private final ImsExcelExportService excelExportService;

    public ImsApprovedDocumentsController(ImsFeatureGuard featureGuard,
                                          ImsControlledDocumentService documentService,
                                          ImsDocumentListService documentLists,
                                          ImsIdentityPort identityPort,
                                          ImsExcelExportService excelExportService) {
        this.featureGuard = featureGuard;
        this.documentService = documentService;
        this.documentLists = documentLists;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
    }

    @PreAuthorize("hasAuthority('IMS_APPROVED_DOCS_PAGE') || hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportExcel(@RequestParam(name = "unitId", required = false) Integer unitId,
                                              @RequestParam(name = "allUnits", defaultValue = "false") boolean allUnits,
                                              @RequestParam(name = "documentType", required = false) String documentType,
                                              @RequestParam(name = "q", required = false) String q,
                                              @RequestParam(name = "sort", required = false) String sort,
                                              @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportApprovedDocuments(principal.getId(), new ImsDocumentListService.Filter(q, null,
                        shownUnit(principal.getId(), unitId, allUnits), documentType), ImsDocumentOrder.of(sort)),
                "ims-approved-documents.xlsx");
    }

    @PreAuthorize("hasAuthority('IMS_APPROVED_DOCS_PAGE') || hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(@RequestParam(name = "unitId", required = false) Integer unitId,
                       @RequestParam(name = "allUnits", defaultValue = "false") boolean allUnits,
                       @RequestParam(name = "documentType", required = false) String documentType,
                       @RequestParam(name = "q", required = false) String q,
                       @RequestParam(name = "sort", required = false) String sort,
                       @RequestParam(name = "page", defaultValue = "1") int page,
                       @RequestParam(name = "size", defaultValue = "15") int size,
                       @AuthenticationPrincipal UserDetailsImpl principal,
                       Model model) {
        featureGuard.requireEnabled();
        int uid = principal.getId();
        Integer effectiveUnitFilter = shownUnit(uid, unitId, allUnits);
        ImsDocumentOrder order = ImsDocumentOrder.of(sort);
        var slice = documentLists.approvedPage(uid,
                new ImsDocumentListService.Filter(q, null, effectiveUnitFilter, documentType), order, page, size);

        model.addAttribute("documents", slice.items());
        model.addAttribute("pageSlice", slice);
        model.addAttribute("units", documentService.selectableUnits(uid, false));
        model.addAttribute("selectedUnitId", effectiveUnitFilter);
        model.addAttribute("selectedType", documentType == null ? "" : documentType);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("allUnits", allUnits);
        model.addAttribute("sort", order.key());
        model.addAttribute("pageQuery", ImsPagination.query("unitId", unitId, "allUnits", allUnits,
                "documentType", documentType, "sort", order.key()));
        return "ims/approved-documents.html";
    }

    /** A person of a unit sees its documents until they ask for another's; who manages documents sees every one. */
    private Integer shownUnit(int userId, Integer unitId, boolean allUnits) {
        if (unitId != null || allUnits || identityPort.isAdmin(userId)
                || identityPort.hasAuthority(userId, "IMS_DOCUMENT_MANAGE")
                || identityPort.hasAuthority(userId, "IMS_DOCUMENT_PUBLISH")) {
            return unitId;
        }
        return identityPort.findUser(userId).map(ImsIdentityPort.UserSummary::orgUnitId).orElse(null);
    }
}

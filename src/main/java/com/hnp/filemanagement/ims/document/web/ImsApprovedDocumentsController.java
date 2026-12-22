package com.hnp.filemanagement.ims.document.web;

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

import java.util.List;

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
    private final ImsIdentityPort identityPort;
    private final ImsExcelExportService excelExportService;

    public ImsApprovedDocumentsController(ImsFeatureGuard featureGuard,
                                          ImsControlledDocumentService documentService,
                                          ImsIdentityPort identityPort,
                                          ImsExcelExportService excelExportService) {
        this.featureGuard = featureGuard;
        this.documentService = documentService;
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
                excelExportService.exportApprovedDocuments(principal.getId(), unitId, allUnits, documentType, q, ImsDocumentOrder.of(sort)),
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
        Integer userUnitId = identityPort.findUser(uid).map(ImsIdentityPort.UserSummary::orgUnitId).orElse(null);
        boolean isAdminOrManager = identityPort.isAdmin(uid)
                || identityPort.hasAuthority(uid, "IMS_DOCUMENT_MANAGE")
                || identityPort.hasAuthority(uid, "IMS_DOCUMENT_PUBLISH");

        // By default, regular unit members see their own unit's approved documents unless they pick another visible filter.
        Integer effectiveUnitFilter = unitId;
        if (effectiveUnitFilter == null && !allUnits && !isAdminOrManager && userUnitId != null) {
            effectiveUnitFilter = userUnitId;
        }

        ImsDocumentOrder order = ImsDocumentOrder.of(sort);
        List<ImsControlledDocumentService.ControlledDocumentDTO> all =
                documentService.listApprovedForViewer(uid, effectiveUnitFilter, documentType, q).stream()
                        .sorted(order.byEffect()).toList();
        ImsPagination.PageSlice<ImsControlledDocumentService.ControlledDocumentDTO> slice =
                ImsPagination.slice(all, page, size);

        model.addAttribute("documents", slice.items());
        model.addAttribute("pageSlice", slice);
        model.addAttribute("units", documentService.selectableUnits(uid, false));
        model.addAttribute("selectedUnitId", effectiveUnitFilter);
        model.addAttribute("userUnitId", userUnitId);
        model.addAttribute("selectedType", documentType == null ? "" : documentType);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("allUnits", allUnits);
        model.addAttribute("sort", order.key());
        model.addAttribute("pageQuery", ImsPagination.query("unitId", unitId, "allUnits", allUnits,
                "documentType", documentType, "sort", order.key()));
        return "ims/approved-documents.html";
    }
}

package com.hnp.filemanagement.doccontrol.document.web;

import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentListService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentOrder;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.doccontrol.DocControlFeatureGuard;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlExcelExportService;
import com.hnp.filemanagement.doccontrol.core.web.DocControlPagination;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentTypeService;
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


/**
 * Dedicated library of Approved / Effective IMS controlled documents so every organizational unit
 * member can quickly browse, search, and download their unit's active procedures, work instructions,
 * forms, and standards.
 */
@Controller
@RequestMapping("/document-control/approved-documents")
public class ApprovedDocumentsController {

    private final DocControlFeatureGuard featureGuard;
    private final ControlledDocumentService documentService;
    private final ControlledDocumentListService documentLists;
    private final ControlledDocumentTypeService documentTypeService;
    private final DocControlIdentityPort identityPort;
    private final DocControlExcelExportService excelExportService;

    public ApprovedDocumentsController(DocControlFeatureGuard featureGuard,
                                          ControlledDocumentService documentService,
                                          ControlledDocumentListService documentLists,
                                          ControlledDocumentTypeService documentTypeService,
                                          DocControlIdentityPort identityPort,
                                          DocControlExcelExportService excelExportService) {
        this.featureGuard = featureGuard;
        this.documentService = documentService;
        this.documentLists = documentLists;
        this.documentTypeService = documentTypeService;
        this.identityPort = identityPort;
        this.excelExportService = excelExportService;
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_APPROVED_DOCS_PAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportExcel(@RequestParam(name = "unitId", required = false) Integer unitId,
                                              @RequestParam(name = "allUnits", defaultValue = "false") boolean allUnits,
                                              @RequestParam(name = "documentType", required = false) String documentType,
                                              @RequestParam(name = "q", required = false) String q,
                                              @RequestParam(name = "sort", required = false) String sort,
                                              @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportApprovedDocuments(principal.getId(), new ControlledDocumentListService.Filter(q, null,
                        shownUnit(principal.getId(), unitId, allUnits), documentType), ControlledDocumentOrder.of(sort)),
                "approved-documents.xlsx");
    }

    @PreAuthorize("hasAuthority('DOC_CONTROL_APPROVED_DOCS_PAGE') || hasAuthority('DOC_CONTROL_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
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
        ControlledDocumentOrder order = ControlledDocumentOrder.of(sort);
        var slice = documentLists.approvedPage(uid,
                new ControlledDocumentListService.Filter(q, null, effectiveUnitFilter, documentType), order, page, size);

        model.addAttribute("documents", slice.items());
        model.addAttribute("pageSlice", slice);
        model.addAttribute("units", documentService.selectableUnits(uid, false));
        model.addAttribute("selectedUnitId", effectiveUnitFilter);
        model.addAttribute("selectedType", documentType == null ? "" : documentType);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("allUnits", allUnits);
        model.addAttribute("sort", order.key());
        model.addAttribute("allDocTypes", documentTypeService.listAll());
        model.addAttribute("docTypeTitles", documentTypeService.titleMap());
        model.addAttribute("pageQuery", DocControlPagination.query("unitId", unitId, "allUnits", allUnits,
                "documentType", documentType, "sort", order.key()));
        return "document-control/approved-documents.html";
    }

    /** A person of a unit sees its documents until they ask for another's; who manages documents sees every one. */
    private Integer shownUnit(int userId, Integer unitId, boolean allUnits) {
        if (unitId != null || allUnits || identityPort.isAdmin(userId)
                || identityPort.hasAuthority(userId, "DOC_CONTROL_DOCUMENT_MANAGE")
                || identityPort.hasAuthority(userId, "DOC_CONTROL_DOCUMENT_PUBLISH")) {
            return unitId;
        }
        return identityPort.findUser(userId).map(DocControlIdentityPort.UserSummary::orgUnitId).orElse(null);
    }
}

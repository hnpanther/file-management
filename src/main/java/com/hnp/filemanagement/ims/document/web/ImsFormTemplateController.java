package com.hnp.filemanagement.ims.document.web;

import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.ImsFeatureGuard;
import com.hnp.filemanagement.ims.core.domain.ImsExcelExportService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.core.web.ImsPagination;
import com.hnp.filemanagement.ims.document.domain.DocxTemplateEngine;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.document.domain.ImsFormTemplateService;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Versioned Form Builder + Word ({@code .docx}) Template Authoring & Submission Controller.
 */
@Controller
@RequestMapping("/ims/templates")
public class ImsFormTemplateController {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ImsFeatureGuard featureGuard;
    private final ImsFormTemplateService templateService;
    private final ImsControlledDocumentService controlledDocumentService;
    private final OrgUnitService orgUnitService;
    private final ImsDocumentPort documentPort;
    private final ImsExcelExportService excelExportService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;

    public ImsFormTemplateController(ImsFeatureGuard featureGuard,
                                     ImsFormTemplateService templateService,
                                     ImsControlledDocumentService controlledDocumentService,
                                     OrgUnitService orgUnitService,
                                     ImsDocumentPort documentPort,
                                     ImsExcelExportService excelExportService,
                                     GlobalGeneralLogging globalGeneralLogging,
                                     UiMessages messages) {
        this.featureGuard = featureGuard;
        this.templateService = templateService;
        this.controlledDocumentService = controlledDocumentService;
        this.orgUnitService = orgUnitService;
        this.documentPort = documentPort;
        this.excelExportService = excelExportService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportExcel(@RequestParam(name = "q", required = false) String q,
                                              @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportFormTemplates(principal.getId(), q),
                "ims-form-templates.xlsx");
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(@RequestParam(name = "q", required = false) String q,
                       @RequestParam(name = "page", defaultValue = "1") int page,
                       @RequestParam(name = "size", defaultValue = "15") int size,
                       @AuthenticationPrincipal UserDetailsImpl principal,
                       Model model) {
        featureGuard.requireEnabled();
        var filtered = templateService.listTemplates(principal.getId()).stream()
                .filter(t -> ImsPagination.matches(q, t.templateKey(), t.title(), t.documentType(), t.ownerUnitName()))
                .toList();
        var slice = ImsPagination.slice(filtered, page, size);
        model.addAttribute("templates", slice.items());
        model.addAttribute("pageSlice", slice);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("submissions", templateService.listSubmissions(principal.getId()));
        model.addAttribute("units", orgUnitService.listActive());
        model.addAttribute("writableFolders", documentPort.listWritableFolders(principal.getId()));
        return "ims/templates-list.html";
    }

    @PreAuthorize("hasAuthority('IMS_FORM_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping
    public String create(@RequestParam("templateKey") String templateKey,
                         @RequestParam("title") String title,
                         @RequestParam(name = "description", required = false) String description,
                         @RequestParam(name = "documentType", defaultValue = "FR") String documentType,
                         @RequestParam(name = "targetFolderId", required = false) Integer targetFolderId,
                         @RequestParam(name = "ownerUnitId", required = false) Integer ownerUnitId,
                         @RequestParam(name = "schemaJson", required = false) String schemaJson,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("create IMS form template key=" + templateKey);
        try {
            ImsFormTemplateService.TemplateDTO created = templateService.createTemplate(
                    templateKey, title, description, documentType, targetFolderId, ownerUnitId,
                    schemaJson, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.template.created", created.title()));
            return "redirect:/ims/templates/" + created.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
            return "redirect:/ims/templates";
        }
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/{externalId}")
    public String detail(@PathVariable("externalId") String externalId,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         Model model) {
        featureGuard.requireEnabled();
        ImsFormTemplateService.TemplateDTO template = templateService.getTemplate(externalId, principal.getId());
        List<ImsFormTemplateService.TemplateVersionDTO> versions = templateService.listVersions(externalId, principal.getId());
        model.addAttribute("template", template);
        model.addAttribute("versions", versions);
        model.addAttribute("latestVersion", versions.isEmpty() ? null : versions.get(0));
        model.addAttribute("publishedVersion", versions.stream().filter(v -> "PUBLISHED".equals(v.status())).findFirst().orElse(null));
        model.addAttribute("writableFolders", documentPort.listWritableFolders(principal.getId()));
        model.addAttribute("controlledDocs", controlledDocumentService.listVisible(principal.getId()));
        return "ims/template-detail.html";
    }

    @PreAuthorize("hasAuthority('IMS_FORM_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/schema")
    public String saveSchema(@PathVariable("externalId") String externalId,
                             @RequestParam("schemaJson") String schemaJson,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("save schema for IMS form template externalId=" + externalId);
        try {
            ImsFormTemplateService.TemplateVersionDTO v = templateService.saveVersionSchema(externalId, schemaJson, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.template.schemaSaved", v.versionNumber()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/templates/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_FORM_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/versions/{versionExternalId}/docx")
    public String uploadDocxTemplate(@PathVariable("externalId") String externalId,
                                     @PathVariable("versionExternalId") String versionExternalId,
                                     @RequestParam("docxFile") MultipartFile docxFile,
                                     @RequestParam(name = "targetFolderId", required = false) Integer targetFolderId,
                                     @AuthenticationPrincipal UserDetailsImpl principal,
                                     RedirectAttributes flash) throws IOException {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("upload Word .docx template version=" + versionExternalId);
        try {
            ImsFormTemplateService.TemplateVersionDTO v = templateService.attachWordTemplate(
                    versionExternalId, docxFile.getOriginalFilename(), docxFile.getBytes(),
                    targetFolderId, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.template.docxUploaded", v.detectedPlaceholders().size()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/templates/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_FORM_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/versions/{versionExternalId}/publish")
    public String publishVersion(@PathVariable("externalId") String externalId,
                                 @PathVariable("versionExternalId") String versionExternalId,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("publish IMS form template version=" + versionExternalId);
        try {
            ImsFormTemplateService.TemplateVersionDTO v = templateService.publishVersion(versionExternalId, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.template.published", v.versionNumber()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/templates/" + externalId;
    }

    @PreAuthorize("hasAuthority('IMS_DOCUMENT_PAGE') || hasAuthority('ADMIN')")
    @GetMapping("/versions/{versionExternalId}/starter.docx")
    public ResponseEntity<byte[]> downloadStarterDocx(@PathVariable("versionExternalId") String versionExternalId,
                                                      @AuthenticationPrincipal UserDetailsImpl principal) {
        featureGuard.requireEnabled();
        ImsFormTemplateService.TemplateVersionDTO v = templateService.getVersion(versionExternalId, principal.getId());
        byte[] bytes = templateService.generateStarterDocx(versionExternalId);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(DocxTemplateEngine.DOCX_CONTENT_TYPE));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("template-v" + v.versionNumber() + "-starter.docx", StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    @PreAuthorize("hasAuthority('IMS_FORM_SUBMIT') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/submit")
    public String submitForm(@PathVariable("externalId") String externalId,
                             @RequestParam("title") String title,
                             @RequestParam(name = "targetFolderId", required = false) Integer targetFolderId,
                             @RequestParam(name = "controlledDocumentId", required = false) Integer controlledDocumentId,
                             HttpServletRequest request,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        featureGuard.requireEnabled();
        globalGeneralLogging.detail("submit IMS form template externalId=" + externalId);
        try {
            Map<String, String> scalars = new LinkedHashMap<>();
            Map<String, List<Map<String, String>>> groups = new LinkedHashMap<>();
            for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
                String param = entry.getKey();
                if (param.startsWith("field_")) {
                    String key = param.substring("field_".length());
                    scalars.put(key, entry.getValue().length > 0 ? entry.getValue()[0] : "");
                } else if (param.startsWith("group_")) {
                    String key = param.substring("group_".length());
                    String rawJson = entry.getValue().length > 0 ? entry.getValue()[0] : "[]";
                    groups.put(key, parseGroupRows(rawJson));
                }
            }
            ImsFormTemplateService.SubmissionDTO sub = templateService.submitForm(
                    externalId, title, scalars, groups, targetFolderId, controlledDocumentId, principal.getId());
            flash.addFlashAttribute("imsSuccess", messages.get("ims.flash.template.submitted", sub.submissionCode()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("imsError", messages.error(e));
        }
        return "redirect:/ims/templates/" + externalId;
    }

    private static List<Map<String, String>> parseGroupRows(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode arr = JSON.readTree(json);
            if (!arr.isArray()) {
                return List.of();
            }
            List<Map<String, String>> rows = new ArrayList<>();
            for (JsonNode item : arr) {
                if (item.isObject()) {
                    Map<String, String> row = new LinkedHashMap<>();
                    item.properties().forEach(e -> row.put(e.getKey(), e.getValue().asString("")));
                    rows.add(row);
                }
            }
            return rows;
        } catch (Exception e) {
            return List.of();
        }
    }
}

package com.hnp.filemanagement.wordtemplate.web;

import com.hnp.filemanagement.doccontrol.core.domain.DocControlExcelExportService;
import com.hnp.filemanagement.doccontrol.core.web.DocControlPagination;
import com.hnp.filemanagement.doccontrol.core.web.DocControlUploads;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateEngine;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateValidator;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateService;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateStorageService;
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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Standalone Versioned Form Builder + Word ({@code .docx}) Template Authoring & Submission Controller.
 * Remains available regardless of whether Document Control is enabled (roadmap 8.27).
 */
@Controller
@RequestMapping("/word-templates")
public class WordTemplateController {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final WordTemplateService templateService;
    private final WordTemplateStorageService storageService;
    private final DocControlExcelExportService excelExportService;
    private final GlobalGeneralLogging globalGeneralLogging;
    private final UiMessages messages;
    private final DocControlUploads uploads;

    public WordTemplateController(WordTemplateService templateService,
                                  WordTemplateStorageService storageService,
                                  DocControlExcelExportService excelExportService,
                                  GlobalGeneralLogging globalGeneralLogging,
                                  UiMessages messages,
                                  DocControlUploads uploads) {
        this.templateService = templateService;
        this.storageService = storageService;
        this.excelExportService = excelExportService;
        this.globalGeneralLogging = globalGeneralLogging;
        this.messages = messages;
        this.uploads = uploads;
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_USE') || hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @GetMapping("/export.xlsx")
    public ResponseEntity<byte[]> exportExcel(@RequestParam(name = "q", required = false) String q,
                                              @AuthenticationPrincipal UserDetailsImpl principal) {
        return ExcelWorkbookBuilder.toResponse(
                excelExportService.exportFormTemplates(principal.getId(), q),
                "word-templates.xlsx");
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_USE') || hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @GetMapping
    public String list(@RequestParam(name = "q", required = false) String q,
                       @RequestParam(name = "page", defaultValue = "1") int page,
                       @RequestParam(name = "size", defaultValue = "15") int size,
                       @RequestParam(name = "folderId", required = false) Integer folderId,
                       @AuthenticationPrincipal UserDetailsImpl principal,
                       Model model) {
        var filtered = templateService.listTemplates(principal.getId()).stream()
                .filter(t -> DocControlPagination.matches(q, t.templateKey(), t.title(), t.documentType(), t.ownerUnitName()))
                .toList();
        var slice = DocControlPagination.slice(filtered, page, size);
        var selectedFolder = folderId == null ? null
                : storageService.writableFolderOption(folderId, principal.getId()).orElse(null);

        model.addAttribute("templates", slice.items());
        model.addAttribute("pageSlice", slice);
        model.addAttribute("q", q == null ? "" : q);
        model.addAttribute("folderId", selectedFolder != null ? selectedFolder.id() : null);
        model.addAttribute("selectedFolderLabel", selectedFolder != null ? selectedFolder.label() : null);
        model.addAttribute("submissions", templateService.latestSubmissions(principal.getId()));
        model.addAttribute("units", templateService.writableUnits(principal.getId()));
        model.addAttribute("writableFolders", storageService.searchWritableFolders("", principal.getId(), 100));
        model.addAttribute("wordTemplateRootConfigured", storageService.configuredWordTemplateRootFolderId().isPresent());
        return "word-templates/templates-list.html";
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping
    public String create(@RequestParam("templateKey") String templateKey,
                         @RequestParam("title") String title,
                         @RequestParam(name = "description", required = false) String description,
                         @RequestParam(name = "documentType", defaultValue = "FR") String documentType,
                         @RequestParam(name = "targetFolderId", required = false) Integer targetFolderId,
                         @RequestParam(name = "fileNamePattern", required = false) String fileNamePattern,
                         @RequestParam(name = "allowTargetOverride", defaultValue = "true") boolean allowTargetOverride,
                         @RequestParam(name = "outputMode", defaultValue = "NEW_OR_VERSION") String outputMode,
                         @RequestParam(name = "ownerUnitId", required = false) Integer ownerUnitId,
                         @RequestParam(name = "schemaJson", required = false) String schemaJson,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         RedirectAttributes flash) {
        globalGeneralLogging.detail("create Word template key=" + templateKey);
        try {
            WordTemplateService.TemplateDTO created = templateService.createTemplate(
                    templateKey, title, description, documentType, targetFolderId,
                    fileNamePattern, allowTargetOverride, outputMode, ownerUnitId,
                    schemaJson, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.template.created", created.title()));
            return "redirect:/word-templates/" + created.externalId();
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
            return "redirect:/word-templates";
        }
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_USE') || hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @GetMapping("/{externalId}")
    public String detail(@PathVariable("externalId") String externalId,
                         @RequestParam(name = "folderId", required = false) Integer folderId,
                         @AuthenticationPrincipal UserDetailsImpl principal,
                         Model model) {
        WordTemplateService.TemplateDTO template = templateService.getTemplate(externalId, principal.getId());
        List<WordTemplateService.TemplateVersionDTO> versions = templateService.listVersions(externalId, principal.getId());
        WordTemplateService.TemplateVersionDTO latestVersion = versions.isEmpty() ? null : versions.getFirst();
        DocxTemplateValidator.ValidationReport validationReport = latestVersion != null
                ? templateService.validateVersion(latestVersion.externalId(), principal.getId()).orElse(null)
                : null;

        Integer effectiveFolderId = (folderId != null && (template.allowTargetOverride() || template.targetFolderId() == null))
                ? folderId : template.targetFolderId();
        var writableFolders = new ArrayList<>(storageService.searchWritableFolders("", principal.getId(), 100));
        if (effectiveFolderId != null && writableFolders.stream().noneMatch(f -> f.id() == effectiveFolderId)) {
            storageService.writableFolderOption(effectiveFolderId, principal.getId()).ifPresent(writableFolders::addFirst);
        }

        model.addAttribute("template", template);
        model.addAttribute("versions", versions);
        model.addAttribute("folderId", effectiveFolderId);
        model.addAttribute("writableFolders", writableFolders);
        model.addAttribute("wordTemplateRootConfigured", storageService.configuredWordTemplateRootFolderId().isPresent());
        model.addAttribute("latestVersion", latestVersion);
        model.addAttribute("validationReport", validationReport);
        model.addAttribute("publishedVersion", versions.stream().filter(v -> "PUBLISHED".equals(v.status())).findFirst().orElse(null));
        return "word-templates/template-detail.html";
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/settings")
    public String updateSettings(@PathVariable("externalId") String externalId,
                                 @RequestParam("title") String title,
                                 @RequestParam(name = "description", required = false) String description,
                                 @RequestParam(name = "targetFolderId", required = false) Integer targetFolderId,
                                 @RequestParam(name = "fileNamePattern", required = false) String fileNamePattern,
                                 @RequestParam(name = "allowTargetOverride", defaultValue = "false") boolean allowTargetOverride,
                                 @RequestParam(name = "outputMode", defaultValue = "NEW_OR_VERSION") String outputMode,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        globalGeneralLogging.detail("update Word template settings externalId=" + externalId);
        try {
            templateService.updateTemplateSettings(externalId, title, description, targetFolderId,
                    fileNamePattern, allowTargetOverride, outputMode, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("wordTemplate.flash.settingsSaved"));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/word-templates/" + externalId;
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/schema")
    public String saveSchema(@PathVariable("externalId") String externalId,
                             @RequestParam("schemaJson") String schemaJson,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        globalGeneralLogging.detail("save schema for Word template externalId=" + externalId);
        try {
            WordTemplateService.TemplateVersionDTO v = templateService.saveVersionSchema(externalId, schemaJson, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.template.schemaSaved", v.versionNumber()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/word-templates/" + externalId;
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/versions/{versionExternalId}/docx")
    public String uploadDocxTemplate(@PathVariable("externalId") String externalId,
                                     @PathVariable("versionExternalId") String versionExternalId,
                                     @RequestParam("docxFile") MultipartFile docxFile,
                                     @AuthenticationPrincipal UserDetailsImpl principal,
                                     RedirectAttributes flash) {
        globalGeneralLogging.detail("upload Word .docx template version=" + versionExternalId);
        try {
            WordTemplateService.TemplateVersionDTO v = templateService.attachWordTemplate(
                    versionExternalId, docxFile.getOriginalFilename(), uploads.contentOf(docxFile),
                    null, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.template.docxUploaded", v.detectedPlaceholders().size()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/word-templates/" + externalId;
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/versions/{versionExternalId}/publish")
    public String publishVersion(@PathVariable("externalId") String externalId,
                                 @PathVariable("versionExternalId") String versionExternalId,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 RedirectAttributes flash) {
        globalGeneralLogging.detail("publish Word template version=" + versionExternalId);
        try {
            WordTemplateService.TemplateVersionDTO v = templateService.publishVersion(versionExternalId, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.template.published", v.versionNumber()));
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return "redirect:/word-templates/" + externalId;
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_USE') || hasAuthority('WORD_TEMPLATE_MANAGE') || hasAuthority('ADMIN')")
    @GetMapping("/versions/{versionExternalId}/starter.docx")
    public ResponseEntity<byte[]> downloadStarterDocx(@PathVariable("versionExternalId") String versionExternalId,
                                                      @AuthenticationPrincipal UserDetailsImpl principal) {
        WordTemplateService.TemplateVersionDTO v = templateService.getVersion(versionExternalId, principal.getId());
        byte[] bytes = templateService.generateStarterDocx(versionExternalId, principal.getId());
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(DocxTemplateEngine.DOCX_CONTENT_TYPE));
        headers.setContentDisposition(ContentDisposition.attachment()
                .filename("template-v" + v.versionNumber() + "-starter.docx", StandardCharsets.UTF_8).build());
        return ResponseEntity.ok().headers(headers).body(bytes);
    }

    @PreAuthorize("hasAuthority('WORD_TEMPLATE_USE') || hasAuthority('ADMIN')")
    @PostMapping("/{externalId}/submit")
    public String submitForm(@PathVariable("externalId") String externalId,
                             @RequestParam("title") String title,
                             @RequestParam(name = "targetFolderId", required = false) Integer targetFolderId,
                             @RequestParam(name = "controlledDocumentId", required = false) Integer controlledDocumentId,
                             HttpServletRequest request,
                             @AuthenticationPrincipal UserDetailsImpl principal,
                             RedirectAttributes flash) {
        globalGeneralLogging.detail("submit Word template externalId=" + externalId);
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
            WordTemplateService.SubmissionDTO sub = templateService.submitForm(
                    externalId, title, scalars, groups, targetFolderId, controlledDocumentId, principal.getId());
            flash.addFlashAttribute("dcSuccess", messages.get("docControl.flash.template.submitted", sub.submissionCode()));
            if (sub.generatedFileRef() != null && sub.generatedFileRef().fileInfoId() != null) {
                flash.addFlashAttribute("generatedFileInfoId", sub.generatedFileRef().fileInfoId());
                flash.addFlashAttribute("generatedFileName", sub.generatedFileRef().fileName());
            }
        } catch (RuntimeException e) {
            flash.addFlashAttribute("dcError", messages.error(e));
        }
        return targetFolderId != null
                ? "redirect:/word-templates/" + externalId + "?folderId=" + targetFolderId
                : "redirect:/word-templates/" + externalId;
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

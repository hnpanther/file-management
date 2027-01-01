package com.hnp.filemanagement.wordtemplate.domain;

import java.util.Optional;
import java.util.HashMap;
import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlNumberingService;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlRecordEventService;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlScopeService;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import org.springframework.security.access.AccessDeniedException;
import com.hnp.filemanagement.wordtemplate.persistence.WordTemplateSubmissionRepository;
import com.hnp.filemanagement.wordtemplate.persistence.WordTemplateRepository;
import com.hnp.filemanagement.wordtemplate.persistence.WordTemplateVersionRepository;
import com.hnp.filemanagement.doccontrol.port.DocControlAuditPort;
import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.validation.ValidationUtil;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Versioned Form Builder + Word ({@code .docx}) Template Fill Service (roadmap 8.2, 8.5).
 *
 * <p>Workflow:
 * <ol>
 *   <li>Create a logical template ({@link WordTemplate}) targeting a DMS folder.</li>
 *   <li>Author a {@code DRAFT} {@link WordTemplateVersion} with closed-type form fields
 *       ({@code text}, {@code textarea}, {@code number}, {@code jalali_date}, {@code select},
 *       {@code checkbox}, {@code repeating_group}) and optionally attach a custom {@code .docx} Word
 *       template (or download a pre-built starter {@code .docx} with matching {@code {{placeholders}}}).</li>
 *   <li>Publish the version — published versions are immutable; edits create version {@code n + 1}.</li>
 *   <li>Users submit the form; server validates every field against the pinned schema, fills the
 *       {@code .docx} template (including repeating table rows), and stores the resulting Word file
 *       in DMS via {@link DocControlDocumentPort} (inheriting SHA-256, history, folder access, search).</li>
 * </ol>
 */
@Service
@Transactional(readOnly = true)
public class WordTemplateService {

    public static final String SUBJECT_TEMPLATE = "FORM_TEMPLATE";
    public static final String SUBJECT_SUBMISSION = "FORM_SUBMISSION";
    private static final Set<String> ALLOWED_FIELD_TYPES = Set.of(
            "text", "textarea", "number", "jalali_date", "select", "checkbox", "repeating_group");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Rows of one repeating group in one submission; past it the Word table is no form any more. */
    static final int MAX_GROUP_ROWS = 500;

    public record FieldDefinition(
            String key,
            String label,
            String type,
            boolean required,
            List<String> options,
            List<FieldDefinition> columns
    ) {}

    public record TemplateDTO(
            int id, String externalId, String templateKey, String title, String description,
            String documentType, Integer targetFolderId, String targetFolderLabel,
            String fileNamePattern, boolean allowTargetOverride, String outputMode,
            Integer ownerUnitId, String ownerUnitName, boolean active,
            Integer publishedVersionNumber, String publishedVersionExternalId, Instant createdAt
    ) {}

    public record TemplateVersionDTO(
            int id, String externalId, int templateId, int versionNumber, String status,
            String schemaJson, List<FieldDefinition> fields,
            DocControlDocumentPort.DocumentRef docxTemplateRef,
            List<String> detectedPlaceholders, Map<String, List<String>> detectedGroups,
            Instant publishedAt, Instant createdAt
    ) {}

    public record SubmissionDTO(
            int id, String externalId, String submissionCode, int templateVersionId,
            String templateTitle, int templateVersionNumber, String title,
            String status, String dataJson, Map<String, Object> parsedData,
            DocControlDocumentPort.DocumentRef generatedFileRef,
            String submittedByName, Instant createdAt
    ) {}

    private final WordTemplateRepository templateRepository;
    private final WordTemplateVersionRepository versionRepository;
    private final WordTemplateSubmissionRepository submissionRepository;
    private final DocxTemplateEngine docxEngine;
    private final DocxTemplateValidator docxValidator;
    private final WordTemplateStorageService storageService;
    private final ObjectProvider<ControlledDocumentAttachmentHook> controlledDocumentHook;
    private final DocControlNumberingService numberingService;
    private final OrgUnitService orgUnitService;
    private final DocControlRecordEventService eventService;
    private final DocControlDocumentPort documentPort;
    private final DocControlScopeService scope;
    private final DocControlIdentityPort identityPort;
    private final DocControlAuditPort auditPort;
    private final JalaliDate jalaliDate;
    private final Clock clock;

    public WordTemplateService(DocControlScopeService scope, WordTemplateRepository templateRepository,
                                  WordTemplateVersionRepository versionRepository,
                                  WordTemplateSubmissionRepository submissionRepository,
                                  DocxTemplateEngine docxEngine,
                                  DocxTemplateValidator docxValidator,
                                  WordTemplateStorageService storageService,
                                  ObjectProvider<ControlledDocumentAttachmentHook> controlledDocumentHook,
                                  DocControlNumberingService numberingService,
                                  OrgUnitService orgUnitService,
                                  DocControlRecordEventService eventService,
                                  DocControlDocumentPort documentPort,
                                  DocControlIdentityPort identityPort,
                                  DocControlAuditPort auditPort,
                                  JalaliDate jalaliDate,
                                  Clock clock) {
        this.templateRepository = templateRepository;
        this.versionRepository = versionRepository;
        this.submissionRepository = submissionRepository;
        this.docxEngine = docxEngine;
        this.docxValidator = docxValidator;
        this.storageService = storageService;
        this.controlledDocumentHook = controlledDocumentHook;
        this.numberingService = numberingService;
        this.orgUnitService = orgUnitService;
        this.eventService = eventService;
        this.documentPort = documentPort;
        this.scope = scope;
        this.identityPort = identityPort;
        this.auditPort = auditPort;
        this.jalaliDate = jalaliDate;
        this.clock = clock;
    }

    public List<OrgUnitService.OrgUnitDTO> writableUnits(int principalId) {
        return scope.selectableUnits(orgUnitService.listActive(), principalId, true, false);
    }

    public List<TemplateDTO> listTemplates(int principalId) {
        Map<Integer, OrgUnitService.OrgUnitDTO> units = orgUnitService.mapAll();
        var visible = scope.readScope(principalId, units.values());
        List<WordTemplate> templates = templateRepository.findAllByOrderByTitleAsc().stream()
                .filter(t -> visible.allows(t.getOwnerUnitId(), Confidentiality.ORDINARY, false)).toList();
        // The published version of each and the few folders they are made in: asked once, not once a template.
        Map<Integer, WordTemplateVersion> published = new HashMap<>();
        for (WordTemplateVersion version : versionRepository.findByStatusAndTemplateIdInOrderByVersionNumberAsc("PUBLISHED",
                templates.stream().map(WordTemplate::getId).toList())) {
            published.put(version.getTemplateId(), version);
        }
        Map<Integer, Optional<String>> folders = new HashMap<>();
        return templates.stream().map(t -> toTemplateDto(t, units, t.getTargetFolderId() == null ? null
                : folders.computeIfAbsent(t.getTargetFolderId(), id -> storageService.folderLabelIfReadable(id, principalId)).orElse(null),
                published.get(t.getId()))).toList();
    }

    public long countTemplates(int principalId) {
        var visible = scope.readScope(principalId, orgUnitService.mapAll().values());
        return templateRepository.findAllByOrderByTitleAsc().stream()
                .filter(t -> visible.allows(t.getOwnerUnitId(), Confidentiality.ORDINARY, false)).count();
    }

    public TemplateDTO getTemplate(String externalId, int principalId) {
        WordTemplate template = requireTemplate(externalId);
        requireUnit(template.getOwnerUnitId(), principalId, false);
        return toTemplateDto(template, orgUnitService.mapAll(), principalId);
    }

    public List<TemplateVersionDTO> listVersions(String templateExternalId, int principalId) {
        WordTemplate t = requireTemplate(templateExternalId);
        requireUnit(t.getOwnerUnitId(), principalId, false);
        return versionRepository.findByTemplateIdOrderByVersionNumberDesc(t.getId()).stream()
                .map(v -> toVersionDto(v, principalId))
                .toList();
    }

    public TemplateVersionDTO getVersion(String versionExternalId, int principalId) {
        var version = requireVersion(versionExternalId);
        requireUnit(templateRepository.findById(version.getTemplateId()).orElseThrow().getOwnerUnitId(), principalId, false);
        return toVersionDto(version, principalId);
    }

    public record SubmissionSummary(String submissionCode, String title, String templateTitle,
                                    int templateVersionNumber, DocControlDocumentPort.DocumentRef generatedFileRef) {}

    /** How many of the forms filled in last the templates' page shows; its export has them all. */
    private static final int LATEST_SUBMISSIONS = 10;

    public List<SubmissionSummary> latestSubmissions(int principalId) {
        return submissions(principalId, Limit.of(LATEST_SUBMISSIONS));
    }

    public List<SubmissionSummary> listSubmissions(int principalId) {
        return submissions(principalId, Limit.unlimited());
    }

    private List<SubmissionSummary> submissions(int principalId, Limit limit) {
        boolean coordinator = identityPort.hasAuthority(principalId, "DOC_CONTROL_COORDINATE");
        var rows = submissionRepository.summaries(principalId, coordinator, limit);
        var files = documentPort.resolveForViewer(rows.stream().filter(row -> row.getFileDetailsId() != null)
                .map(WordTemplateService::generatedFile).collect(Collectors.toSet()), principalId);
        return rows.stream()
                .map(row -> new SubmissionSummary(row.getSubmissionCode(), row.getTitle(), row.getTemplateTitle(),
                        row.getVersionNumber(), row.getFileDetailsId() == null ? null : files.get(generatedFile(row))))
                .toList();
    }

    private static DocControlDocumentPort.FileKey generatedFile(WordTemplateSubmissionRepository.Summary row) {
        return new DocControlDocumentPort.FileKey(row.getFileInfoId(), row.getFileDetailsId());
    }

    public SubmissionDTO getSubmission(String externalId, int principalId) {
        WordTemplateSubmission s = submissionRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("form submission not found"));
        if (!s.getSubmittedByUserId().equals(principalId) && !identityPort.hasAuthority(principalId, "DOC_CONTROL_COORDINATE")) {
            throw new AccessDeniedException("another user's form submission");
        }
        return toSubmissionDto(s, principalId);
    }

    @Transactional
    public TemplateDTO createTemplate(String templateKey, String title, String description,
                                      String documentType, Integer targetFolderId, Integer ownerUnitId,
                                      String initialSchemaJson, int principalId) {
        return createTemplate(templateKey, title, description, documentType, targetFolderId,
                null, true, "NEW_OR_VERSION", ownerUnitId, initialSchemaJson, principalId);
    }

    @Transactional
    public TemplateDTO createTemplate(String templateKey, String title, String description,
                                      String documentType, Integer targetFolderId,
                                      String fileNamePattern, boolean allowTargetOverride, String outputMode,
                                      Integer ownerUnitId, String initialSchemaJson, int principalId) {
        String key = requireText(templateKey, "templateKey").toUpperCase().replaceAll("[^A-Z0-9_-]", "_");
        String cleanTitle = requireText(title, "title");
        if (templateRepository.findByTemplateKeyIgnoreCase(key).isPresent()) {
            throw new DuplicateResourceException("word template key already exists: " + key);
        }
        requireUnit(ownerUnitId, principalId, true);
        if (targetFolderId != null) {
            storageService.requireValidTargetFolder(targetFolderId, principalId);
        }
        String normalizedSchema = validateAndNormalizeSchema(
                (initialSchemaJson == null || initialSchemaJson.isBlank()) ? defaultSchemaJson() : initialSchemaJson);

        Instant now = Instant.now(clock);
        WordTemplate template = new WordTemplate();
        template.setExternalId(UUID.randomUUID().toString());
        template.setTemplateKey(key);
        template.setTitle(cleanTitle);
        template.setDescription(description != null ? description.trim() : null);
        template.setDocumentType(documentType != null && !documentType.isBlank() ? documentType.trim().toUpperCase() : "FR");
        template.setTargetFolderId(targetFolderId);
        template.setFileNamePattern(normalizeFileNamePattern(fileNamePattern));
        template.setAllowTargetOverride(allowTargetOverride);
        template.setOutputMode(normalizeOutputMode(outputMode));
        template.setOwnerUnitId(ownerUnitId);
        template.setActive(true);
        template.setCreatedByUserId(principalId);
        template.setCreatedAt(now);
        template.setUpdatedAt(now);
        templateRepository.save(template);

        WordTemplateVersion v1 = new WordTemplateVersion();
        v1.setExternalId(UUID.randomUUID().toString());
        v1.setTemplateId(template.getId());
        v1.setVersionNumber(1);
        v1.setSchemaJson(normalizedSchema);
        v1.setStatus("DRAFT");
        v1.setCreatedByUserId(principalId);
        v1.setCreatedAt(now);
        versionRepository.save(v1);

        eventService.record(SUBJECT_TEMPLATE, template.getId(), "CREATE", null, "DRAFT",
                principalId, null, Map.of("key", key, "version", 1));
        auditPort.record(EntityEnum.WordTemplate, template.getId(), ActionEnum.CREATE, principalId,
                "CREATE WORD TEMPLATE", "Create word template " + key);
        return toTemplateDto(template, orgUnitService.mapAll(), principalId);
    }

    @Transactional
    public TemplateDTO updateTemplateSettings(String templateExternalId, String title, String description,
                                              Integer targetFolderId, String fileNamePattern,
                                              boolean allowTargetOverride, String outputMode,
                                              int principalId) {
        WordTemplate template = requireTemplate(templateExternalId);
        requireUnit(template.getOwnerUnitId(), principalId, true);
        if (targetFolderId != null) {
            storageService.requireValidTargetFolder(targetFolderId, principalId);
        }
        template.setTitle(requireText(title, "title"));
        template.setDescription(description != null ? description.trim() : null);
        template.setTargetFolderId(targetFolderId);
        template.setFileNamePattern(normalizeFileNamePattern(fileNamePattern));
        template.setAllowTargetOverride(allowTargetOverride);
        template.setOutputMode(normalizeOutputMode(outputMode));
        template.setUpdatedAt(Instant.now(clock));

        auditPort.record(EntityEnum.WordTemplate, template.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE WORD TEMPLATE SETTINGS", "Update settings for template " + template.getTemplateKey());
        return toTemplateDto(template, orgUnitService.mapAll(), principalId);
    }

    @Transactional
    public TemplateVersionDTO saveVersionSchema(String templateExternalId, String schemaJson, int principalId) {
        WordTemplate template = requireTemplate(templateExternalId);
        requireUnit(template.getOwnerUnitId(), principalId, true);
        String normalized = validateAndNormalizeSchema(schemaJson);
        Instant now = Instant.now(clock);

        // If the latest version is still DRAFT, update it in place; otherwise clone a new DRAFT version
        // so published versions remain immutable forever (roadmap 8.5 #1).
        List<WordTemplateVersion> existing = versionRepository.findByTemplateIdOrderByVersionNumberDesc(template.getId());
        WordTemplateVersion target;
        if (!existing.isEmpty() && "DRAFT".equals(existing.get(0).getStatus())) {
            target = existing.get(0);
            target.setSchemaJson(normalized);
        } else {
            int nextNum = existing.isEmpty() ? 1 : existing.get(0).getVersionNumber() + 1;
            target = new WordTemplateVersion();
            target.setExternalId(UUID.randomUUID().toString());
            target.setTemplateId(template.getId());
            target.setVersionNumber(nextNum);
            target.setSchemaJson(normalized);
            if (!existing.isEmpty()) {
                target.setDocxFileInfoId(existing.get(0).getDocxFileInfoId());
                target.setDocxFileDetailsId(existing.get(0).getDocxFileDetailsId());
                target.setPlaceholdersJson(existing.get(0).getPlaceholdersJson());
            }
            target.setStatus("DRAFT");
            target.setCreatedByUserId(principalId);
            target.setCreatedAt(now);
            versionRepository.save(target);
        }

        template.setUpdatedAt(now);
        auditPort.record(EntityEnum.WordTemplate, template.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE FORM SCHEMA", "Update schema for template " + template.getTemplateKey() + " v" + target.getVersionNumber());
        return toVersionDto(target, principalId);
    }

    /**
     * Uploads and validates a Word ({@code .docx}) template file for the draft version, storing it
     * inside the dedicated Word Templates root folder and auto-extracting all {@code {{placeholders}}}.
     */
    @Transactional
    public TemplateVersionDTO attachWordTemplate(String versionExternalId, String originalFileName,
                                                 DocControlContent content, Integer targetFolderOverride, int principalId) {
        WordTemplateVersion version = requireVersion(versionExternalId);
        if (!"DRAFT".equals(version.getStatus())) {
            throw new BusinessException("cannot modify a published template version; create a new draft version first");
        }
        WordTemplate template = templateRepository.findById(version.getTemplateId()).orElseThrow();
        requireUnit(template.getOwnerUnitId(), principalId, true);
        if (originalFileName == null || !originalFileName.toLowerCase().endsWith(".docx")) {
            throw new InvalidDataException("template file must have .docx extension", "docControl.template.error.invalidDocx");
        }

        // Validate .docx structure and extract placeholders BEFORE storing bytes.
        DocxTemplateEngine.ExtractedPlaceholders extracted = docxEngine.extractPlaceholders(wordBytesOf(content));
        String safeFileName = template.getTemplateKey() + "-template-v" + version.getVersionNumber() + ".docx";
        DocControlDocumentPort.StoredDocument stored = storageService.storeRawTemplateDocx(
                template.getTemplateKey(), safeFileName, content,
                "Word template for " + template.getTitle() + " v" + version.getVersionNumber(), principalId);

        version.setDocxFileInfoId(stored.fileInfoId());
        version.setDocxFileDetailsId(stored.fileDetailsId());
        version.setPlaceholdersJson(serializePlaceholders(extracted));

        auditPort.record(EntityEnum.WordTemplate, template.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "UPLOAD WORD TEMPLATE", "Upload .docx template for " + template.getTemplateKey()
                        + " v" + version.getVersionNumber() + " placeholders=" + extracted.fields().size());
        return toVersionDto(version, principalId);
    }

    /**
     * Runs pre-publish validation on a template version's uploaded {@code .docx} file against its
     * field schema, returning empty when no custom {@code .docx} is attached yet.
     */
    public Optional<DocxTemplateValidator.ValidationReport> validateVersion(String versionExternalId, int principalId) {
        WordTemplateVersion version = requireVersion(versionExternalId);
        WordTemplate template = templateRepository.findById(version.getTemplateId()).orElseThrow();
        requireUnit(template.getOwnerUnitId(), principalId, false);
        if (version.getDocxFileDetailsId() == null) {
            return Optional.empty();
        }
        byte[] docxBytes = storageService.readRawTemplateBytes(
                version.getDocxFileDetailsId(), principalId, DocxTemplateEngine.MAX_BYTES);
        return Optional.of(docxValidator.validate(docxBytes, parseFields(version.getSchemaJson())));
    }

    /** A Word file is worked on whole, in memory: one larger than the engine opens is not read. */
    private static byte[] wordBytesOf(DocControlContent content) {
        if (DocControlContent.isMissing(content)) {
            throw new InvalidDataException("no template file", "docControl.template.error.invalidDocx");
        }
        if (content.size() > DocxTemplateEngine.MAX_BYTES) {
            throw DocxTemplateEngine.tooLarge();
        }
        try (InputStream in = content.open()) {
            return in.readNBytes(DocxTemplateEngine.MAX_BYTES);
        } catch (IOException e) {
            throw new BusinessException("could not read the uploaded template");
        }
    }

    @Transactional
    public TemplateVersionDTO publishVersion(String versionExternalId, int principalId) {
        WordTemplateVersion version = requireVersion(versionExternalId);
        if (!"DRAFT".equals(version.getStatus())) {
            throw new BusinessException("only DRAFT template versions can be published");
        }
        WordTemplate template = templateRepository.findById(version.getTemplateId()).orElseThrow();
        requireUnit(template.getOwnerUnitId(), principalId, true);

        // Pre-publish validation (roadmap 8.27 step 6): block publish on unknown placeholders,
        // unclosed/mismatched loops, or failed dry-run trial fill.
        if (version.getDocxFileDetailsId() != null) {
            byte[] docxBytes = storageService.readRawTemplateBytes(
                    version.getDocxFileDetailsId(), principalId, DocxTemplateEngine.MAX_BYTES);
            DocxTemplateValidator.ValidationReport report = docxValidator.validate(
                    docxBytes, parseFields(version.getSchemaJson()));
            if (!report.unknownPlaceholders().isEmpty()) {
                throw new InvalidDataException(
                        "template .docx contains unknown placeholders: " + String.join(", ", report.unknownPlaceholders()),
                        "wordTemplate.validation.unknownPlaceholders",
                        String.join(", ", report.unknownPlaceholders()));
            }
            if (!report.loopErrors().isEmpty()) {
                throw new InvalidDataException(
                        "template .docx contains invalid or unclosed loops: " + String.join(", ", report.loopErrors()),
                        "wordTemplate.validation.loopErrors",
                        String.join(", ", report.loopErrors()));
            }
            if (report.dryRunError() != null) {
                throw new InvalidDataException(
                        "template .docx dry-run fill failed: " + report.dryRunError(),
                        "wordTemplate.validation.dryRunFailed");
            }
        }

        // Archive previous published versions (existing submissions remain pinned to them).
        for (WordTemplateVersion other : versionRepository.findByTemplateIdOrderByVersionNumberDesc(template.getId())) {
            if ("PUBLISHED".equals(other.getStatus())) {
                other.setStatus("ARCHIVED");
            }
        }
        Instant now = Instant.now(clock);
        version.setStatus("PUBLISHED");
        version.setPublishedByUserId(principalId);
        version.setPublishedAt(now);
        template.setUpdatedAt(now);

        eventService.record(SUBJECT_TEMPLATE, template.getId(), "PUBLISH_VERSION", "DRAFT", "PUBLISHED",
                principalId, null, Map.of("version", version.getVersionNumber()));
        auditPort.record(EntityEnum.WordTemplate, template.getId(), ActionEnum.UPDATE_VALUES, principalId,
                "PUBLISH WORD TEMPLATE", "Publish " + template.getTemplateKey() + " v" + version.getVersionNumber());
        return toVersionDto(version, principalId);
    }

    /** Generates a ready-to-style RTL Persian starter {@code .docx} containing all form placeholders. */
    public byte[] generateStarterDocx(String versionExternalId, int principalId) {
        WordTemplateVersion version = requireVersion(versionExternalId);
        WordTemplate template = templateRepository.findById(version.getTemplateId()).orElseThrow();
        requireUnit(template.getOwnerUnitId(), principalId, false);
        List<FieldDefinition> fields = parseFields(version.getSchemaJson());

        Map<String, String> keyValues = new LinkedHashMap<>();
        keyValues.put("کد سند / ثبت", "{{submission_code}}");
        keyValues.put("عنوان", "{{submission_title}}");
        keyValues.put("تاریخ ثبت", "{{submitted_date_jalali}}");
        keyValues.put("تکمیل‌کننده", "{{submitted_by}}");

        List<String> tableHeaders = new ArrayList<>();
        List<List<String>> tableRows = new ArrayList<>();

        for (FieldDefinition f : fields) {
            if ("repeating_group".equals(f.type())) {
                if (tableHeaders.isEmpty() && f.columns() != null && !f.columns().isEmpty()) {
                    List<String> rowCells = new ArrayList<>();
                    for (int i = 0; i < f.columns().size(); i++) {
                        FieldDefinition col = f.columns().get(i);
                        tableHeaders.add(col.label());
                        String cell = "{{" + col.key() + "}}";
                        if (i == 0) cell = "{{#" + f.key() + "}}" + cell;
                        if (i == f.columns().size() - 1) cell = cell + "{{/" + f.key() + "}}";
                        rowCells.add(cell);
                    }
                    tableRows.add(rowCells);
                }
            } else {
                keyValues.put(f.label(), "{{" + f.key() + "}}");
            }
        }
        return docxEngine.createSimpleRtlDocx(
                template.getTitle(),
                "قالب نمونه Word — می‌توانید ظاهر، لوگو و فونت را در Microsoft Word ویرایش کرده و مجدداً بارگذاری کنید.",
                keyValues, tableHeaders, tableRows);
    }

    /** The rows of a repeating group: the template's columns only, each checked as a field of its own; an empty row is no row. */
    private static List<Map<String, String>> checkedRows(FieldDefinition group, List<Map<String, String>> submitted) {
        List<FieldDefinition> columns = group.columns() == null ? List.of() : group.columns();
        List<Map<String, String>> rows = new ArrayList<>();
        for (Map<String, String> raw : submitted) {
            if (columns.stream().allMatch(c -> isUntouched(c, raw.get(c.key())))) {
                continue;
            }
            if (rows.size() == MAX_GROUP_ROWS) {
                throw new InvalidDataException("repeating group '" + group.key() + "' has more than " + MAX_GROUP_ROWS
                        + " rows", "docControl.error.tooManyRows", MAX_GROUP_ROWS);
            }
            Map<String, String> row = new LinkedHashMap<>();
            columns.forEach(c -> row.put(c.key(), checkedValue(c, raw.get(c.key()))));
            rows.add(row);
        }
        return rows;
    }

    private static boolean isUntouched(FieldDefinition column, String raw) {
        return raw == null || raw.isBlank() || ("checkbox".equals(column.type()) && !isChecked(raw.trim()));
    }

    private static boolean isChecked(String value) {
        return "true".equalsIgnoreCase(value) || "on".equalsIgnoreCase(value) || "1".equals(value);
    }

    /** One submitted value as the document will carry it, or the refusal its field's definition asks for. */
    private static String checkedValue(FieldDefinition f, String raw) {
        String val = raw == null ? "" : raw.trim();
        if ("checkbox".equals(f.type())) {
            return isChecked(val) ? "بله" : "خیر";
        }
        if (val.isEmpty()) {
            if (f.required()) {
                throw new InvalidDataException("field '" + f.key() + "' is required", "docControl.error.requiredField");
            }
            return val;
        }
        if ("number".equals(f.type())) {
            try {
                Double.parseDouble(val);
            } catch (NumberFormatException ex) {
                throw new InvalidDataException("field '" + f.key() + "' must be numeric", "docControl.error.invalidNumber");
            }
        }
        if ("select".equals(f.type()) && f.options() != null && !f.options().isEmpty() && !f.options().contains(val)) {
            throw new InvalidDataException("invalid option for field '" + f.key() + "'", "docControl.error.invalidInput");
        }
        return val;
    }

    /**
     * Validates submitted form values against the pinned published template version, generates the
     * filled Word ({@code .docx}) document, stores it in DMS, and optionally registers a controlled
     * document revision.
     */
    @Transactional
    public SubmissionDTO submitForm(String templateExternalId, String submissionTitle,
                                    Map<String, String> scalarInputs,
                                    Map<String, List<Map<String, String>>> groupInputs,
                                    Integer targetFolderIdOverride, Integer controlledDocumentId,
                                    int principalId) {
        WordTemplate template = requireTemplate(templateExternalId);
        requireUnit(template.getOwnerUnitId(), principalId, false);
        WordTemplateVersion version = versionRepository
                .findFirstByTemplateIdAndStatusOrderByVersionNumberDesc(template.getId(), "PUBLISHED")
                .orElseThrow(() -> new BusinessException("template has no published version yet"));

        String cleanTitle = requireText(submissionTitle, "title");
        List<FieldDefinition> fields = parseFields(version.getSchemaJson());
        Map<String, String> validatedScalars = new LinkedHashMap<>();
        Map<String, List<Map<String, String>>> validatedGroups = new LinkedHashMap<>();

        for (FieldDefinition f : fields) {
            if ("repeating_group".equals(f.type())) {
                List<Map<String, String>> rows = checkedRows(f,
                        groupInputs == null ? List.of() : groupInputs.getOrDefault(f.key(), List.of()));
                if (f.required() && rows.isEmpty()) {
                    throw new InvalidDataException("repeating group '" + f.label() + "' requires at least one row",
                            "docControl.error.requiredField");
                }
                validatedGroups.put(f.key(), rows);
            } else {
                validatedScalars.put(f.key(), checkedValue(f, scalarInputs == null ? null : scalarInputs.get(f.key())));
            }
        }

        Instant now = Instant.now(clock);
        String jalaliYear = String.valueOf(jalaliDate.monthOf(now).year());
        String submissionCode = numberingService.nextCode(template.getTemplateKey(), jalaliYear);
        DocControlIdentityPort.UserSummary submitter = identityPort.requireUser(principalId);
        String formattedToday = jalaliDate.format(now);
        String safeDate = formattedToday.replace('/', '-');

        // Resolve target working folder BEFORE generating bytes (roadmap 8.27 step 2).
        Integer folderId = resolveOutputFolderId(template, targetFolderIdOverride);

        // Build complete placeholder map (user fields + standard system metadata fields).
        Map<String, String> allValues = new LinkedHashMap<>(validatedScalars);
        allValues.put("submission_code", submissionCode);
        allValues.put("submission_title", cleanTitle);
        allValues.put("submitted_by", submitter.displayLabel());
        allValues.put("submitted_date_jalali", formattedToday);
        allValues.put("template_key", template.getTemplateKey());
        allValues.put("template_title", template.getTitle());
        allValues.put("document_type", template.getDocumentType());
        allValues.put("today", formattedToday);
        allValues.put("date", safeDate);
        allValues.put("code", submissionCode);
        allValues.put("title", cleanTitle);

        byte[] generatedDocx;
        if (version.getDocxFileDetailsId() != null) {
            byte[] templateBytes = storageService.readRawTemplateBytes(
                    version.getDocxFileDetailsId(), principalId, DocxTemplateEngine.MAX_BYTES);
            generatedDocx = docxEngine.fill(templateBytes, allValues, validatedGroups);
        } else {
            Map<String, String> summaryKv = new LinkedHashMap<>();
            summaryKv.put("کد فرم", submissionCode);
            summaryKv.put("عنوان", cleanTitle);
            summaryKv.put("تاریخ ثبت", formattedToday);
            summaryKv.put("تکمیل‌کننده", submitter.displayLabel());
            for (FieldDefinition f : fields) {
                if (!"repeating_group".equals(f.type())) {
                    summaryKv.put(f.label(), validatedScalars.getOrDefault(f.key(), ""));
                }
            }
            generatedDocx = docxEngine.createSimpleRtlDocx(template.getTitle(), cleanTitle, summaryKv, null, null);
        }

        String outputFileName = renderOutputFileName(template.getFileNamePattern(), allValues, submissionCode);
        DocControlDocumentPort.StoredDocument stored = storageService.storeGeneratedOutput(
                folderId, outputFileName, generatedDocx,
                template.getTitle() + " — " + cleanTitle,
                template.getOutputMode(), principalId);
        Integer storedFileInfoId = stored.fileInfoId();
        Integer storedFileDetailsId = stored.fileDetailsId();
        String status = "GENERATED";
        if (controlledDocumentId != null) {
            ControlledDocumentAttachmentHook hook = controlledDocumentHook.getIfAvailable();
            if (hook != null) {
                hook.attachGeneratedRevision(
                        controlledDocumentId, storedFileInfoId, storedFileDetailsId,
                        "تولید خودکار از قالب " + submissionCode, principalId);
            }
        }

        WordTemplateSubmission submission = new WordTemplateSubmission();
        submission.setExternalId(UUID.randomUUID().toString());
        submission.setSubmissionCode(submissionCode);
        submission.setTemplateVersionId(version.getId());
        submission.setControlledDocumentId(controlledDocumentId);
        submission.setTitle(cleanTitle);
        submission.setDataJson(serializeSubmissionData(validatedScalars, validatedGroups));
        submission.setGeneratedFileInfoId(storedFileInfoId);
        submission.setGeneratedFileDetailsId(storedFileDetailsId);
        submission.setStatus(status);
        submission.setSubmittedByUserId(principalId);
        submission.setCreatedAt(now);
        submission.setUpdatedAt(now);
        submissionRepository.save(submission);

        eventService.record(SUBJECT_SUBMISSION, submission.getId(), "SUBMIT", null, status,
                principalId, null, Map.of("code", submissionCode, "templateVersion", version.getVersionNumber()));
        auditPort.record(EntityEnum.WordTemplateSubmission, submission.getId(), ActionEnum.CREATE, principalId,
                "SUBMIT WORD TEMPLATE", "Generate document " + submissionCode + " from template " + template.getTemplateKey());
        return toSubmissionDto(submission, principalId);
    }

    // ------------------------------------------------------------------ JSON schema helpers

    public String validateAndNormalizeSchema(String schemaJson) {
        try {
            JsonNode root = JSON.readTree(schemaJson);
            JsonNode fieldsNode = root.isArray() ? root : root.get("fields");
            if (fieldsNode == null || !fieldsNode.isArray() || fieldsNode.isEmpty()) {
                throw new InvalidDataException("schema must contain a non-empty 'fields' array",
                        "docControl.template.error.invalidSchema");
            }
            ArrayNode normalizedFields = JSON.createArrayNode();
            Set<String> seenKeys = new java.util.HashSet<>();
            for (JsonNode fn : fieldsNode) {
                ObjectNode clean = normalizeFieldNode(fn, seenKeys);
                normalizedFields.add(clean);
            }
            ObjectNode wrapper = JSON.createObjectNode();
            wrapper.set("fields", normalizedFields);
            return JSON.writeValueAsString(wrapper);
        } catch (InvalidDataException e) {
            throw e;
        } catch (Exception e) {
            throw new InvalidDataException("invalid JSON schema syntax", "docControl.template.error.invalidSchema");
        }
    }

    private ObjectNode normalizeFieldNode(JsonNode fn, Set<String> seenKeys) {
        String key = fn.path("key").asString("").trim();
        String label = fn.path("label").asString("").trim();
        String type = fn.path("type").asString("text").trim().toLowerCase();
        if (key.isEmpty() || !key.matches("[a-zA-Z0-9_.-]{1,64}")) {
            throw new InvalidDataException("invalid field key: " + key, "docControl.template.error.invalidSchema");
        }
        if (!seenKeys.add(key.toLowerCase())) {
            throw new InvalidDataException("duplicate field key: " + key, "docControl.template.error.invalidSchema");
        }
        if (label.isEmpty()) {
            label = key;
        }
        if (!ALLOWED_FIELD_TYPES.contains(type)) {
            throw new InvalidDataException("unsupported field type: " + type, "docControl.template.error.invalidSchema");
        }
        ObjectNode out = JSON.createObjectNode();
        out.put("key", key);
        out.put("label", label);
        out.put("type", type);
        out.put("required", fn.path("required").asBoolean(false));
        if (fn.has("options") && fn.get("options").isArray()) {
            ArrayNode opts = JSON.createArrayNode();
            for (JsonNode o : fn.get("options")) {
                String v = o.asString("").trim();
                if (!v.isEmpty()) opts.add(v);
            }
            out.set("options", opts);
        }
        if ("repeating_group".equals(type) && fn.has("columns") && fn.get("columns").isArray()) {
            ArrayNode cols = JSON.createArrayNode();
            Set<String> colKeys = new java.util.HashSet<>();
            for (JsonNode c : fn.get("columns")) {
                cols.add(normalizeFieldNode(c, colKeys));
            }
            out.set("columns", cols);
        }
        return out;
    }

    public List<FieldDefinition> parseFields(String schemaJson) {
        try {
            JsonNode root = JSON.readTree(schemaJson);
            JsonNode fieldsNode = root.isArray() ? root : root.get("fields");
            if (fieldsNode == null || !fieldsNode.isArray()) {
                return List.of();
            }
            List<FieldDefinition> result = new ArrayList<>();
            for (JsonNode fn : fieldsNode) {
                result.add(toFieldDef(fn));
            }
            return result;
        } catch (Exception e) {
            return List.of();
        }
    }

    private FieldDefinition toFieldDef(JsonNode fn) {
        List<String> opts = new ArrayList<>();
        if (fn.has("options") && fn.get("options").isArray()) {
            for (JsonNode o : fn.get("options")) opts.add(o.asString(""));
        }
        List<FieldDefinition> cols = new ArrayList<>();
        if (fn.has("columns") && fn.get("columns").isArray()) {
            for (JsonNode c : fn.get("columns")) cols.add(toFieldDef(c));
        }
        return new FieldDefinition(
                fn.path("key").asString(""),
                fn.path("label").asString(""),
                fn.path("type").asString("text"),
                fn.path("required").asBoolean(false),
                List.copyOf(opts),
                List.copyOf(cols));
    }

    private static String defaultSchemaJson() {
        return """
                {
                  "fields": [
                    {"key": "purpose", "label": "هدف", "type": "textarea", "required": true},
                    {"key": "scope", "label": "دامنه کاربرد", "type": "textarea", "required": true},
                    {"key": "owner_role", "label": "مسئول اجرا", "type": "text", "required": true},
                    {"key": "effective_date", "label": "تاریخ اجرا", "type": "jalali_date", "required": false}
                  ]
                }
                """;
    }

    private String serializePlaceholders(DocxTemplateEngine.ExtractedPlaceholders p) {
        try {
            ObjectNode root = JSON.createObjectNode();
            ArrayNode f = JSON.createArrayNode();
            p.fields().forEach(f::add);
            root.set("fields", f);
            ObjectNode g = JSON.createObjectNode();
            p.groups().forEach((k, v) -> {
                ArrayNode arr = JSON.createArrayNode();
                v.forEach(arr::add);
                g.set(k, arr);
            });
            root.set("groups", g);
            return JSON.writeValueAsString(root);
        } catch (Exception e) {
            return null;
        }
    }

    private String serializeSubmissionData(Map<String, String> scalars,
                                           Map<String, List<Map<String, String>>> groups) {
        try {
            ObjectNode root = JSON.createObjectNode();
            scalars.forEach(root::put);
            groups.forEach((k, rows) -> {
                ArrayNode arr = JSON.createArrayNode();
                for (Map<String, String> row : rows) {
                    ObjectNode obj = JSON.createObjectNode();
                    row.forEach(obj::put);
                    arr.add(obj);
                }
                root.set(k, arr);
            });
            return JSON.writeValueAsString(root);
        } catch (Exception e) {
            return "{}";
        }
    }

    private WordTemplate requireTemplate(String externalId) {
        return templateRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("form template not found"));
    }

    private WordTemplateVersion requireVersion(String externalId) {
        return versionRepository.findByExternalId(externalId)
                .orElseThrow(() -> new ResourceNotFoundException("form template version not found"));
    }

    private TemplateDTO toTemplateDto(WordTemplate t, Map<Integer, OrgUnitService.OrgUnitDTO> units, int principalId) {
        String folderLabel = t.getTargetFolderId() == null ? null
                : storageService.folderLabelIfReadable(t.getTargetFolderId(), principalId).orElse(null);
        WordTemplateVersion pub = versionRepository
                .findFirstByTemplateIdAndStatusOrderByVersionNumberDesc(t.getId(), "PUBLISHED").orElse(null);
        return toTemplateDto(t, units, folderLabel, pub);
    }

    private static TemplateDTO toTemplateDto(WordTemplate t, Map<Integer, OrgUnitService.OrgUnitDTO> units, String folderLabel,
                                             WordTemplateVersion pub) {
        OrgUnitService.OrgUnitDTO u = t.getOwnerUnitId() == null ? null : units.get(t.getOwnerUnitId());
        return new TemplateDTO(
                t.getId(), t.getExternalId(), t.getTemplateKey(), t.getTitle(), t.getDescription(),
                t.getDocumentType(), t.getTargetFolderId(), folderLabel,
                t.getFileNamePattern(), t.isAllowTargetOverride(), t.getOutputMode(),
                t.getOwnerUnitId(), u != null ? u.name() : null, t.isActive(),
                pub != null ? pub.getVersionNumber() : null,
                pub != null ? pub.getExternalId() : null,
                t.getCreatedAt());
    }

    private TemplateVersionDTO toVersionDto(WordTemplateVersion v, int principalId) {
        List<String> fields = new ArrayList<>();
        Map<String, List<String>> groups = new LinkedHashMap<>();
        if (v.getPlaceholdersJson() != null) {
            try {
                JsonNode root = JSON.readTree(v.getPlaceholdersJson());
                if (root.has("fields")) {
                    for (JsonNode n : root.get("fields")) fields.add(n.asString(""));
                }
                if (root.has("groups")) {
                    root.get("groups").properties().forEach(entry -> {
                        List<String> cols = new ArrayList<>();
                        for (JsonNode c : entry.getValue()) cols.add(c.asString(""));
                        groups.put(entry.getKey(), List.copyOf(cols));
                    });
                }
            } catch (Exception ignored) {
            }
        }
        DocControlDocumentPort.DocumentRef ref = v.getDocxFileDetailsId() == null ? null
                : documentPort.resolveForViewer(v.getDocxFileInfoId(), v.getDocxFileDetailsId(), principalId);
        return new TemplateVersionDTO(
                v.getId(), v.getExternalId(), v.getTemplateId(), v.getVersionNumber(), v.getStatus(),
                v.getSchemaJson(), parseFields(v.getSchemaJson()), ref,
                List.copyOf(fields), groups, v.getPublishedAt(), v.getCreatedAt());
    }

    private SubmissionDTO toSubmissionDto(WordTemplateSubmission s, int principalId) {
        WordTemplateVersion v = versionRepository.findById(s.getTemplateVersionId()).orElse(null);
        WordTemplate t = v == null ? null : templateRepository.findById(v.getTemplateId()).orElse(null);
        DocControlIdentityPort.UserSummary user = identityPort.findUser(s.getSubmittedByUserId()).orElse(null);
        DocControlDocumentPort.DocumentRef ref = s.getGeneratedFileDetailsId() == null ? null
                : documentPort.resolveForViewer(s.getGeneratedFileInfoId(), s.getGeneratedFileDetailsId(), principalId);
        Map<String, Object> parsed = new LinkedHashMap<>();
        try {
            JsonNode node = JSON.readTree(s.getDataJson());
            node.properties().forEach(e -> parsed.put(e.getKey(), e.getValue().isValueNode()
                    ? e.getValue().asString("") : e.getValue().toString()));
        } catch (Exception ignored) {
        }
        return new SubmissionDTO(
                s.getId(), s.getExternalId(), s.getSubmissionCode(), s.getTemplateVersionId(),
                t != null ? t.getTitle() : "", v != null ? v.getVersionNumber() : 0,
                s.getTitle(), s.getStatus(), s.getDataJson(), parsed, ref,
                user != null ? user.displayLabel() : "#" + s.getSubmittedByUserId(),
                s.getCreatedAt());
    }

    private static String requireText(String v, String field) {
        if (v == null || v.isBlank()) {
            throw new InvalidDataException(field + " is required", "docControl.error.requiredField");
        }
        return v.trim();
    }

    private void requireUnit(Integer unit, int userId, boolean writing) {
        if (writing) {
            scope.requireWrite(userId, unit, Confidentiality.ORDINARY, false, "form template");
        } else {
            scope.requireRead(userId, unit, Confidentiality.ORDINARY, false, "form template");
        }
    }

    private Integer resolveOutputFolderId(WordTemplate template, Integer overrideFolderId) {
        if (overrideFolderId != null) {
            if (!template.isAllowTargetOverride()
                    && template.getTargetFolderId() != null
                    && !template.getTargetFolderId().equals(overrideFolderId)) {
                throw new InvalidDataException(
                        "target folder override is disabled for template " + template.getTemplateKey(),
                        "wordTemplate.error.overrideDisabled");
            }
            return overrideFolderId;
        }
        if (template.getTargetFolderId() != null) {
            return template.getTargetFolderId();
        }
        throw new InvalidDataException(
                "target folder is required to save the generated Word document",
                "wordTemplate.error.targetFolderRequired");
    }

    static String renderOutputFileName(String pattern, Map<String, String> values, String fallbackCode) {
        String templatePattern = (pattern == null || pattern.isBlank()) ? "{{submission_code}}" : pattern.trim();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.-]+)\\s*}}").matcher(templatePattern);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(templatePattern, last, m.start());
            String val = values.getOrDefault(m.group(1), "");
            sb.append(val == null ? "" : val);
            last = m.end();
        }
        sb.append(templatePattern, last, templatePattern.length());

        String rendered = sb.toString().trim();
        if (rendered.toLowerCase().endsWith(".docx")) {
            rendered = rendered.substring(0, rendered.length() - 5);
        }
        // Replace illegal path characters and control chars with '-' and collapse runs.
        rendered = rendered.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", "-")
                .replaceAll("-{2,}", "-")
                .replaceAll("^[\\s.-]+|[\\s.-]+$", "")
                .trim();
        int maxBase = ValidationUtil.MAX_FILE_NAME_LENGTH - 5; // reserve ".docx"
        if (rendered.length() > maxBase) {
            rendered = rendered.substring(0, maxBase).replaceAll("[\\s.]+$", "");
        }
        String candidate = rendered.isEmpty() ? fallbackCode + ".docx" : rendered + ".docx";
        if (!ValidationUtil.checkCorrectFileName(candidate)) {
            return fallbackCode + ".docx";
        }
        return candidate;
    }

    private static String normalizeFileNamePattern(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String clean = raw.trim();
        return clean.length() > 200 ? clean.substring(0, 200) : clean;
    }

    private static String normalizeOutputMode(String raw) {
        return "NEW_FILE".equalsIgnoreCase(raw) ? "NEW_FILE" : "NEW_OR_VERSION";
    }
}

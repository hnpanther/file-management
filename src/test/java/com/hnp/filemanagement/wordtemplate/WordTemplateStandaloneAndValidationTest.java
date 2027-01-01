package com.hnp.filemanagement.wordtemplate;

import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.FolderService;
import com.hnp.filemanagement.folder.domain.FolderTreeDeleteService;
import com.hnp.filemanagement.folder.domain.UserFolderGrant;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateEngine;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateValidator;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateProvenanceService;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateService;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateTrashPurgeGuard;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end verification of roadmap 8.27 steps 1, 2, and 6:
 * dedicated raw Word templates root folder, pre-publish .docx validation, saving generated files
 * into real user working folders with filename patterns and DMS write-access enforcement,
 * provenance on {@code /files/file-info/{id}}, and recycle bin purge protection.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = "filemanagement.folder-access.enabled=true")
class WordTemplateStandaloneAndValidationTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private WordTemplateService templateService;
    @Autowired private WordTemplateProvenanceService provenanceService;
    @Autowired private WordTemplateTrashPurgeGuard purgeGuard;
    @Autowired private com.hnp.filemanagement.wordtemplate.domain.WordTemplateStorageService storageService;
    @Autowired private DocxTemplateEngine docxEngine;
    @Autowired private DocxTemplateValidator validator;
    @Autowired private AppSettingService appSettingService;
    @Autowired private FolderService folderService;
    @Autowired private FolderRepository folderRepository;
    @Autowired private FolderAccessService folderAccessService;
    @Autowired private FolderTreeDeleteService folderTreeDeleteService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private EntityManager entityManager;

    private User admin;
    private User regularUser;
    private int dcRootId;
    private int wtRootId;
    private Folder workFolder;
    private Folder readOnlyFolder;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> roleRepository.save(TestData.role(FixedRole.ADMIN.roleName())));
        admin = TestData.user();
        admin.setUsername("wtadmin" + TestData.nextSequence());
        admin.setRoles(Set.of(adminRole));
        admin = userRepository.save(admin);

        regularUser = TestData.user();
        regularUser.setUsername("wtuser" + TestData.nextSequence());
        regularUser = userRepository.save(regularUser);

        int seq = TestData.nextSequence();
        dcRootId = appSettingService.createAndSelectDocControlRootFolder("DC_WT_" + seq, admin.getId());
        wtRootId = appSettingService.createAndSelectWordTemplateRootFolder("WT_RAW_" + seq, admin.getId());

        int workId = folderService.create(folderService.root().getId(), "Contracts_" + seq, "قراردادها", null, "Contracts", admin.getId()).id();
        workFolder = folderRepository.findById(workId).orElseThrow();

        int roId = folderService.create(folderService.root().getId(), "ArchiveRO_" + seq, "آرشیو فقط‌خواندنی", null, "ArchiveRO", admin.getId()).id();
        readOnlyFolder = folderRepository.findById(roId).orElseThrow();

        grantUserFolder(regularUser, workFolder, FolderPermission.WRITE);
        grantUserFolder(regularUser, readOnlyFolder, FolderPermission.READ);
        entityManager.flush();
    }

    @Test
    @DisplayName("Word Templates root folder cannot match Document Control root and is protected from deletion and direct writes")
    void dedicatedWordTemplateRootFolderProtection() {
        assertThatThrownBy(() -> appSettingService.setWordTemplateRootFolderId(dcRootId, admin.getId()))
                .isInstanceOfSatisfying(InvalidDataException.class,
                        e -> assertThat(e.getMessageCode()).contains("generalSettings.rootFolder.conflict"));

        assertThatThrownBy(() -> folderTreeDeleteService.deleteEmpty(wtRootId, admin.getId()))
                .isInstanceOf(DependencyResourceException.class);
        assertThatThrownBy(() -> folderTreeDeleteService.deleteTree(wtRootId, admin.getId()))
                .isInstanceOf(DependencyResourceException.class);

        Folder wtRoot = folderRepository.findById(wtRootId).orElseThrow();
        var adminAccess = folderAccessService.accessFor(admin.getId());
        assertThatThrownBy(() -> folderAccessService.requireWriteAccess(adminAccess, wtRoot))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("Pre-publish validation hard-blocks unknown placeholders and unclosed loops while warning on unused fields")
    void prePublishValidationBlocksErrorsAndWarnsOnUnusedFields() {
        String schema = """
                {
                  "fields": [
                    {"key": "contract_no", "label": "شماره قرارداد", "type": "text", "required": true},
                    {"key": "vendor", "label": "طرف قرارداد", "type": "text", "required": false},
                    {"key": "items", "label": "اقلام", "type": "repeating_group", "required": false, "columns": [
                      {"key": "name", "label": "نام", "type": "text", "required": true}
                    ]}
                  ]
                }
                """;
        var tpl = templateService.createTemplate("WT_VAL_" + TestData.nextSequence(),
                "قالب قرارداد", null, "FR", workFolder.getId(),
                "{{contract_no}}-{{date}}", true, "NEW_OR_VERSION", null, schema, admin.getId());
        var v1 = templateService.listVersions(tpl.externalId(), admin.getId()).getFirst();

        // 1. Unknown placeholder -> publish hard-blocked
        byte[] unknownDocx = docxEngine.createSimpleRtlDocx("قرارداد", null,
                Map.of("شماره", "{{contract_no}}", "اشتباه", "{{non_existent_key}}"), null, null);
        templateService.attachWordTemplate(v1.externalId(), "bad-unknown.docx", DocControlContent.of(unknownDocx), null, admin.getId());
        assertThatThrownBy(() -> templateService.publishVersion(v1.externalId(), admin.getId()))
                .isInstanceOfSatisfying(InvalidDataException.class, e -> {
                    assertThat(e.getMessageCode()).contains("wordTemplate.validation.unknownPlaceholders");
                    assertThat(e.getMessage()).contains("non_existent_key");
                });

        // 2. Unclosed repeating loop -> publish hard-blocked
        byte[] unclosedLoopDocx = docxEngine.createSimpleRtlDocx("قرارداد", null,
                Map.of("شماره", "{{contract_no}}"),
                List.of("اقلام"),
                List.of(List.of("{{#items}}{{name}}")));
        templateService.attachWordTemplate(v1.externalId(), "bad-loop.docx", DocControlContent.of(unclosedLoopDocx), null, admin.getId());
        assertThatThrownBy(() -> templateService.publishVersion(v1.externalId(), admin.getId()))
                .isInstanceOfSatisfying(InvalidDataException.class,
                        e -> assertThat(e.getMessageCode()).contains("wordTemplate.validation.loopErrors"));

        // 3. Valid placeholders with unused schema field ('vendor', '#items') -> warning only, publish SUCCEEDS!
        byte[] partialDocx = docxEngine.createSimpleRtlDocx("قرارداد", null,
                Map.of("شماره", "{{contract_no}}", "کد", "{{submission_code}}"), null, null);
        templateService.attachWordTemplate(v1.externalId(), "good-partial.docx", DocControlContent.of(partialDocx), null, admin.getId());

        DocxTemplateValidator.ValidationReport report = templateService.validateVersion(v1.externalId(), admin.getId()).orElseThrow();
        assertThat(report.valid()).isTrue();
        assertThat(report.hasErrors()).isFalse();
        assertThat(report.unusedSchemaFields()).contains("vendor", "#items");

        var published = templateService.publishVersion(v1.externalId(), admin.getId());
        assertThat(published.status()).isEqualTo("PUBLISHED");
    }

    @Test
    @DisplayName("Generated .docx lands in user working folder with filename pattern, honors write access & output mode, and displays provenance")
    void workingFolderOutputFilenamePatternPermissionsAndProvenance() throws Exception {
        String schema = """
                {
                  "fields": [
                    {"key": "contract_no", "label": "شماره قرارداد", "type": "text", "required": true}
                  ]
                }
                """;
        var tpl = templateService.createTemplate("WT_OUT_" + TestData.nextSequence(),
                "قالب قرارداد رسمی", null, "FR", null,
                "Contract-{{contract_no}}", true, "NEW_OR_VERSION", null, schema, admin.getId());
        var v1 = templateService.listVersions(tpl.externalId(), admin.getId()).getFirst();
        byte[] docx = docxEngine.createSimpleRtlDocx("قرارداد", null,
                Map.of("شماره", "{{contract_no}}", "تاریخ", "{{today}}"), null, null);
        var attached = templateService.attachWordTemplate(v1.externalId(), "contract.docx", DocControlContent.of(docx), null, admin.getId());
        templateService.publishVersion(v1.externalId(), admin.getId());

        // Missing target folder is rejected clearly
        assertThatThrownBy(() -> templateService.submitForm(tpl.externalId(), "بدون پوشه",
                Map.of("contract_no", "405-100"), Map.of(), null, null, regularUser.getId()))
                .isInstanceOfSatisfying(InvalidDataException.class,
                        e -> assertThat(e.getMessageCode()).contains("wordTemplate.error.targetFolderRequired"));

        // Submitting into a READ-only folder is refused (user folder WRITE grants strictly enforced!)
        assertThatThrownBy(() -> templateService.submitForm(tpl.externalId(), "تلاش غیرمجاز",
                Map.of("contract_no", "405-100"), Map.of(), readOnlyFolder.getId(), null, regularUser.getId()))
                .isInstanceOf(AccessDeniedException.class);

        // Submitting into a WRITABLE folder succeeds with rendered filename pattern!
        var sub1 = templateService.submitForm(tpl.externalId(), "قرارداد اول",
                Map.of("contract_no", "405-100"), Map.of(), workFolder.getId(), null, regularUser.getId());
        assertThat(sub1.generatedFileRef()).isNotNull();
        assertThat(sub1.generatedFileRef().fileName()).isEqualTo("Contract-405-100.docx");
        assertThat(sub1.generatedFileRef().version()).isEqualTo(1);

        // Second submission with same filename under NEW_OR_VERSION creates version 2 of the same file!
        var sub2 = templateService.submitForm(tpl.externalId(), "قرارداد اول — اصلاحیه",
                Map.of("contract_no", "405-100"), Map.of(), workFolder.getId(), null, regularUser.getId());
        assertThat(sub2.generatedFileRef().fileInfoId()).isEqualTo(sub1.generatedFileRef().fileInfoId());
        assertThat(sub2.generatedFileRef().version()).isEqualTo(2);

        // Switching to NEW_FILE rejects duplicate filename in the same folder
        templateService.updateTemplateSettings(tpl.externalId(), tpl.title(), null, workFolder.getId(),
                "Contract-{{contract_no}}", false, "NEW_FILE", admin.getId());
        assertThatThrownBy(() -> templateService.submitForm(tpl.externalId(), "تکراری",
                Map.of("contract_no", "405-100"), Map.of(), workFolder.getId(), null, regularUser.getId()))
                .isInstanceOf(DuplicateResourceException.class);

        // Overriding target folder when allowTargetOverride=false is refused
        assertThatThrownBy(() -> templateService.submitForm(tpl.externalId(), "تغییر پوشه غیرمجاز",
                Map.of("contract_no", "405-200"), Map.of(), readOnlyFolder.getId(), null, regularUser.getId()))
                .isInstanceOfSatisfying(InvalidDataException.class,
                        e -> assertThat(e.getMessageCode()).contains("wordTemplate.error.overrideDisabled"));

        // Provenance service & /files/file-info/{id} render template title and version number
        var provenance = provenanceService.ofFile(sub1.generatedFileRef().fileInfoId()).orElseThrow();
        assertThat(provenance.templateTitle()).isEqualTo("قالب قرارداد رسمی");
        assertThat(provenance.versionNumber()).isEqualTo(1);

        entityManager.flush();
        entityManager.clear();

        mockMvc.perform(get("/files/file-info/" + sub1.generatedFileRef().fileInfoId())
                        .with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"file-word-template-provenance\"")))
                .andExpect(content().string(containsString("قالب قرارداد رسمی")));

        // Trash purge guard protects both raw template file and generated file
        assertThat(purgeGuard.reasonFileCannotBePurged(attached.docxTemplateRef().fileInfoId())).isPresent();
        assertThat(purgeGuard.reasonFileCannotBePurged(sub1.generatedFileRef().fileInfoId())).isPresent();
    }

    @Test
    @DisplayName("Regular user only sees and can pick folders where they hold WRITE access, never read-only, secret, or protected folders")
    void writableFolderPickerStrictlyScopedAndNeverLeaksUnauthorizedFolders() throws Exception {
        int secretId = folderService.create(folderService.root().getId(), "TopSecret_" + TestData.nextSequence(),
                "محرمانه_مخفی", null, "TopSecret", admin.getId()).id();
        String schema = """
                {"fields": [{"key": "note", "label": "یادداشت", "type": "text", "required": true}]}
                """;
        var tpl = templateService.createTemplate("WT_SCOPE_" + TestData.nextSequence(),
                "قالب عمومی", null, "FR", null, null, true, "NEW_OR_VERSION", null, schema, admin.getId());
        var v1 = templateService.listVersions(tpl.externalId(), admin.getId()).getFirst();
        templateService.publishVersion(v1.externalId(), admin.getId());

        // Service-level picker returns ONLY workFolder for regularUser (never readOnlyFolder, secretFolder, dcRoot, wtRoot)
        var options = storageService.searchWritableFolders("", regularUser.getId(), 100);
        assertThat(options).extracting(com.hnp.filemanagement.wordtemplate.domain.WordTemplateStorageService.FolderOption::id)
                .containsExactly(workFolder.getId())
                .doesNotContain(readOnlyFolder.getId(), secretId, dcRootId, wtRootId);

        entityManager.flush();
        entityManager.clear();

        // Passing secretId or readOnlyFolderId in ?folderId reveals nothing on /word-templates or /word-templates/{id}
        var userPrincipal = principal(regularUser, PermissionEnum.WORD_TEMPLATE_USE);
        String listHtml = mockMvc.perform(get("/word-templates").param("folderId", String.valueOf(secretId))
                        .with(user(userPrincipal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(listHtml).doesNotContain("محرمانه_مخفی").doesNotContain("آرشیو فقط‌خواندنی");

        String detailHtml = mockMvc.perform(get("/word-templates/" + tpl.externalId())
                        .param("folderId", String.valueOf(readOnlyFolder.getId()))
                        .with(user(userPrincipal)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(detailHtml).contains("قراردادها")
                .doesNotContain("محرمانه_مخفی")
                .doesNotContain("آرشیو فقط‌خواندنی")
                .doesNotContain("WT_RAW_")
                .doesNotContain("DC_WT_");
    }

    private void grantUserFolder(User user, Folder folder, FolderPermission perm) {
        entityManager.persist(new UserFolderGrant(user, folder, perm));
    }

    private static UserDetailsImpl principal(User u, PermissionEnum... perms) {
        UserDetailsImpl p = new UserDetailsImpl();
        p.setId(u.getId());
        p.setUsername(u.getUsername());
        p.setPassword("x");
        p.setEnabled(1);
        p.setState(0);
        p.setLoginType(0);
        p.setPermissions(List.of(perms));
        return p;
    }
}

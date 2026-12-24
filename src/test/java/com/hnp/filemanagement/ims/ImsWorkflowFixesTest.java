package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.ims.port.ImsContent;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.springframework.security.access.AccessDeniedException;
import com.hnp.filemanagement.ims.document.domain.ImsFormTemplateService;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.folder.domain.FolderContentService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.bootstrap.DataInitializer;
import com.hnp.filemanagement.identity.security.UserDetailsServiceImpl;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.domain.DocxTemplateEngine;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end verification of IMS controlled-document operational fixes:
 * <ol>
 *   <li>Normal user submits and replaces draft Word files inside the configured IMS root folder
 *       with {@code folder-access.enabled=true} and ZERO DMS folder grants (cannot browse IMS in Explorer).</li>
 *   <li>No one (even IMS manager / ADMIN) can configure approval stages while a revision is in {@code DRAFT}.</li>
 *   <li>All non-admin IMS managers receive notifications AND pooled Task Inbox items on
 *       {@code DRAFT -> PENDING_IMS_CHECK} and {@code IN_REVIEW -> APPROVED}; when one acts, all sibling
 *       manager tasks close automatically.</li>
 *   <li>Multi-approver stages ({@code ANY} and {@code ALL}) and org-unit member/supervisor removal.</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true"})
class ImsWorkflowFixesTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private javax.sql.DataSource dataSource;
    @Autowired private DataInitializer initializer;
    @Autowired private com.hnp.filemanagement.identity.domain.UserService userService;
    @Autowired private UserDetailsServiceImpl userDetailsService;
    @Autowired private ImsControlledDocumentService documentService;
    @Autowired private OrgUnitService orgUnitService;
    @Autowired private AppSettingService appSettingService;
    @Autowired private FolderAccessService folderAccessService;
    @Autowired private FolderRepository folderRepository;
    @Autowired private FolderContentService explorer;
    @Autowired private DocxTemplateEngine docxTemplateEngine;
    @Autowired private WorkTaskService workTaskService;
    @Autowired private NotificationService notificationService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private EntityManager entityManager;
    @Autowired private com.hnp.filemanagement.folder.domain.FileTreeService tree;
    @Autowired private com.hnp.filemanagement.file.domain.ObsoleteRevisions obsoleteRevisions;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

    private User admin;
    private User regularAuthor;
    private User imsManager1;
    private User imsManager2;
    private User approver1A;
    private User approver1B;
    private User approver2A;
    private User approver2B;
    private OrgUnitService.OrgUnitDTO unit;
    private int imsRootId;

    @Test
    @DisplayName("Seeded USER plus IMS_MANAGER can coordinate IMS without platform administration or direct DMS access")
    void combinedFixedRolesRespectBusinessBoundaries() throws Exception {
        initializer.initialize();
        Role base = roleRepository.findByRoleNameIgnoreCase("USER").orElseThrow();
        Role coordinator = roleRepository.findByRoleNameIgnoreCase("IMS_MANAGER").orElseThrow();
        User manager = TestData.user();
        manager.setRoles(Set.of(base, coordinator));
        manager.setOrgUnitId(unit.id());
        userRepository.saveAndFlush(manager);
        var principal = userDetailsService.loadUserByUsername(manager.getUsername());
        var expected = EnumSet.copyOf(FixedRole.USER.permissions());
        expected.addAll(FixedRole.IMS_MANAGER.permissions());
        assertThat(principal.getAuthorities()).extracting(a -> a.getAuthority())
                .containsExactlyInAnyOrderElementsOf(expected.stream().map(Enum::name).toList());
        var auth = user(principal);
        for (String page : List.of("/ims", "/ims/inbox", "/ims/documents", "/ims/approved-documents",
                "/ims/templates", "/ims/audits", "/ims/capa", "/ims/settings/org-units",
                "/ims/settings/standards", "/ims/settings/lookups")) {
            mockMvc.perform(get(page).with(auth)).andExpect(status().isOk());
        }
        for (String page : List.of("/roles", "/roles/create", "/users", "/settings/general",
                "/settings/webhooks", "/settings/folder-webhooks")) {
            mockMvc.perform(get(page).with(auth)).andExpect(status().isForbidden());
        }
        long count = roleRepository.count();
        mockMvc.perform(post("/roles").param("roleName", "UNAUTHORIZED").with(csrf()).with(auth))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/roles/{id}/copy", coordinator.getId()).param("newRoleName", "UNAUTHORIZED")
                .with(csrf()).with(auth)).andExpect(status().isForbidden());
        assertThat(roleRepository.count()).isEqualTo(count);
        mockMvc.perform(post("/ims/settings/org-units/{id}/toggle", unit.id()).param("name", unit.name())
                .param("active", "false").with(csrf()).with(auth))
                .andExpect(status().isForbidden());
        Folder root = folderRepository.findById(imsRootId).orElseThrow();
        var access = folderAccessService.accessFor(manager.getId());
        assertThat(access.canRead(root.getPath())).isFalse();
        assertThat(access.canWrite(root.getPath())).isFalse();
        assertThatThrownBy(() -> folderAccessService.requireWriteAccess(access, root))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("A USER submits to a dual-role manager who may start review but cannot replace the author's file")
    void combinedManagerCoordinatesAnotherUnitsDraft() throws Exception {
        initializer.initialize();
        Role base = roleRepository.findByRoleNameIgnoreCase("USER").orElseThrow();
        Role coordinator = roleRepository.findByRoleNameIgnoreCase("IMS_MANAGER").orElseThrow();
        User manager = TestData.user();
        manager.setRoles(Set.of(base, coordinator));
        userRepository.save(manager);
        User author = TestData.user();
        author.setRoles(Set.of(base));
        author.setOrgUnitId(unit.id());
        userRepository.saveAndFlush(author);
        var auth = user(userDetailsService.loadUserByUsername(manager.getUsername()));
        byte[] bytes = docxTemplateEngine.createSimpleRtlDocx("Test", "v1", Map.of("a", "b"), null, null);
        var doc = documentService.createWithUpload("WI", null, "Production", unit.id(),
                "production.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(bytes), 12,
                ImsConfidentiality.ORDINARY, author.getId());
        var rev = documentService.listRevisions(doc.externalId(), author.getId()).getFirst();
        mockMvc.perform(get("/ims/documents/{id}", doc.externalId()).with(auth)).andExpect(status().isOk());
        assertThatThrownBy(() -> documentService.updateDraftRevisionWithUpload(doc.externalId(), rev.externalId(),
                null, "changed.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(bytes), "edit", manager.getId()))
                .isInstanceOf(AccessDeniedException.class);
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "check", author.getId());
        assertThat(documentService.listDocumentInboxItemsForUser(manager.getId()))
                .anyMatch(item -> item.documentExternalId().equals(doc.externalId()));
        assertThatThrownBy(() -> documentService.approveRevision(doc.externalId(), rev.externalId(),
                "premature", manager.getId())).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> documentService.submitRevisionForReview(doc.externalId(), rev.externalId(),
                manager.getId())).isInstanceOf(InvalidDataException.class);
        documentService.submitRevisionForReview(doc.externalId(), rev.externalId(), "SEQUENTIAL",
                List.of(new ImsControlledDocumentService.ApproverSpec(approver1A.getId(), "review", 1, "ALL")),
                manager.getId());
        var step = documentService.listPendingApprovalsForUser(approver1A.getId()).getFirst();
        assertThatThrownBy(() -> documentService.decideApprovalStep(doc.externalId(), rev.externalId(),
                step.stepExternalId(), true, "not assigned", manager.getId())).isInstanceOf(AccessDeniedException.class);
        assertThat(documentService.listRevisions(doc.externalId(), manager.getId()).getFirst().status())
                .isEqualTo("IN_REVIEW");
    }

    @Test
    @DisplayName("An explicitly assigned administrator keeps their own review history after demotion but loses legacy publisher tasks")
    void formerAdminOnlyKeepsPersonalReview() throws Exception {
        initializer.initialize();
        User reviewer = TestData.user();
        reviewer.setRoles(new HashSet<>(admin.getRoles()));
        userRepository.saveAndFlush(reviewer);
        int uid = reviewer.getId();
        int author = regularAuthor.getId();
        var doc = documentService.createWithUpload("WI", null, "Review", unit.id(), "one.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(docxTemplateEngine.createSimpleRtlDocx("Review", "v1", Map.of(), null, null)),
                12, ImsConfidentiality.ORDINARY, author);
        var rev = documentService.listRevisions(doc.externalId(), author).getFirst();
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), null, author);
        assertThat(notificationService.unreadCount(uid)).isZero();
        documentService.submitRevisionForReview(doc.externalId(), rev.externalId(),
                List.of(new ImsControlledDocumentService.ApproverSpec(uid, "review")), imsManager1.getId());
        assertThat(notificationService.unreadCount(uid)).isOne();
        var step = documentService.listPendingApprovalsForUser(uid).getFirst();
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), step.stepExternalId(), true, "ok", uid);
        assertThat(workTaskService.countOpenInbox(uid)).isZero();
        // Recreate a pre-upgrade pooled finalization assignment.
        var stale = workTaskService.createTask("CONTROLLED_DOCUMENT", doc.id(), unit.id(), "DOCUMENT_FINALIZE",
                "legacy", null, uid, null, null, null, "/ims/documents/" + doc.externalId(), false, uid);
        int baseId = roleRepository.findByRoleNameIgnoreCase("USER").orElseThrow().getId();
        userService.updateUserRoles(uid, List.of(baseId), admin.getId());
        entityManager.flush();
        entityManager.clear();
        assertThat(workTaskService.getByExternalId(stale.externalId()).status().name()).isEqualTo("CANCELLED");
        assertThat(documentService.listDocumentInboxItemsForUser(uid)).isEmpty();
        assertThat(workTaskService.countOpenInbox(uid)).isZero();
        assertThat(documentService.recentDecisions(uid)).extracting(ImsControlledDocumentService.Decision::status)
                .containsExactly("APPROVED");
        var auth = user(userDetailsService.loadUserByUsername(reviewer.getUsername()));
        mockMvc.perform(get("/ims/inbox").with(auth)).andExpect(status().isOk())
                .andExpect(content().string(containsString(doc.externalId())));
        mockMvc.perform(get("/ims/documents/{id}", doc.externalId()).with(auth)).andExpect(status().isOk())
                .andExpect(content().string(not(containsString("/revisions\""))));
        assertThatThrownBy(() -> documentService.addRevision(doc.externalId(), null, null, uid))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("Upgrade cancels obsolete pooled tasks without touching explicit approvals or active publishers")
    void retireLegacyAssignments() {
        var doc = documentService.createWithUpload("WI", null, "Upgrade", unit.id(), "one.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(docxTemplateEngine.createSimpleRtlDocx("Test", "v1", Map.of(), null, null)),
                12, ImsConfidentiality.ORDINARY, regularAuthor.getId());
        String link = "/ims/documents/" + doc.externalId();
        var legacy = workTaskService.createTask("CONTROLLED_DOCUMENT", doc.id(), unit.id(), "DOCUMENT_FINALIZE",
                "legacy", null, regularAuthor.getId(), null, null, null, link, false, admin.getId());
        var personal = workTaskService.createTask("CONTROLLED_DOCUMENT", doc.id(), unit.id(), "DOCUMENT_APPROVAL",
                "personal", null, admin.getId(), null, null, null, link, false, admin.getId());
        var active = workTaskService.createTask("CONTROLLED_DOCUMENT", doc.id(), unit.id(), "DOCUMENT_FINALIZE",
                "current", null, imsManager1.getId(), null, null, null, link, false, admin.getId());
        assertThat(workTaskService.countOpenInbox(regularAuthor.getId())).isZero();
        entityManager.flush();
        entityManager.clear();
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new org.springframework.core.io.ClassPathResource(
                        "db/migration/V3.32__Retire_stale_document_assignments.sql")).execute(dataSource);
        assertThat(workTaskService.getByExternalId(legacy.externalId()).status().name()).isEqualTo("CANCELLED");
        assertThat(workTaskService.getByExternalId(personal.externalId()).status().name()).isEqualTo("OPEN");
        assertThat(workTaskService.getByExternalId(active.externalId()).status().name()).isEqualTo("OPEN");
    }

    @Test
    @DisplayName("An assignee without the CAPA page opens only their own action and sees their submission in history")
    void directTaskLinkIsPersonal() throws Exception {
        int executor = regularAuthor.getId();
        var task = workTaskService.createTask("CAPA_CASE", 123, unit.id(), "CAPA_ACTION", "Own action",
                "Personal task", executor, approver1A.getId(), null, null, "/ims/capa/hidden", admin.getId());
        var link = notificationService.listForUser(executor, true, 10).getFirst().linkUrl();
        assertThat(link).isEqualTo("/ims/inbox?task=" + task.externalId());
        mockMvc.perform(get(link).with(user(principalOf(approver1B, PermissionEnum.IMS_INBOX_PAGE))))
                .andExpect(status().isOk()).andExpect(content().string(not(containsString("Personal task"))));
        var auth = user(principalOf(regularAuthor, PermissionEnum.IMS_INBOX_PAGE, PermissionEnum.IMS_TASK_ACTION));
        mockMvc.perform(get(link).with(auth)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Personal task")));
        assertThat(notificationService.unreadCount(executor)).isZero();
        workTaskService.submitTask(task.externalId(), "Submitted report", null, executor, false);
        mockMvc.perform(get("/ims/inbox").with(auth)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Submitted report")))
                .andExpect(content().string(not(containsString("Personal task"))));
    }

    @Test
    @DisplayName("Changing a live ALL stage preserves its rule and resolves the return queue only after the last return")
    void changingReviewersPreservesStageAndInbox() throws Exception {
        int author = regularAuthor.getId();
        int manager = imsManager1.getId();
        int peer = imsManager2.getId();
        var created = documentService.createWithUpload("WI", null, "QA", unit.id(), "one.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(docxTemplateEngine.createSimpleRtlDocx("Test", "v1", Map.of(), null, null)),
                12, ImsConfidentiality.ORDINARY, author);
        var doc = created.externalId();
        var rev = documentService.listRevisions(doc, author).getFirst().externalId();
        documentService.sendDraftToImsCheck(doc, rev, null, author);
        var route = List.of(
                new ImsControlledDocumentService.ApproverSpec(approver1A.getId(), "A", 1, "ALL"),
                new ImsControlledDocumentService.ApproverSpec(approver1B.getId(), "B", 1, "ALL"));
        assertThatThrownBy(() -> documentService.submitRevisionForReview(doc, rev, route, author))
                .isInstanceOf(AccessDeniedException.class);
        documentService.submitRevisionForReview(doc, rev, route, manager);
        var a = documentService.listPendingApprovalsForUser(approver1A.getId()).getFirst().stepExternalId();
        var b = documentService.listPendingApprovalsForUser(approver1B.getId()).getFirst().stepExternalId();
        assertThatThrownBy(() -> documentService.addApproverStep(doc, rev, approver2A.getId(), "C", 1, "ANY", manager))
                .isInstanceOf(InvalidDataException.class);
        assertThatThrownBy(() -> documentService.replaceApproverStep(doc, rev, a, approver1B.getId(), "duplicate", manager))
                .isInstanceOf(InvalidDataException.class);
        assertThatThrownBy(() -> documentService.returnRevisionToDraft(doc, rev, "no permission", approver1A.getId()))
                .isInstanceOf(AccessDeniedException.class);
        documentService.decideApprovalStep(doc, rev, a, false, "return A", approver1A.getId());
        documentService.decideApprovalStep(doc, rev, b, false, "return B", approver1B.getId());
        assertThat(workTaskService.countOpenInbox(peer)).isOne();
        assertThat(notificationService.unreadCount(peer)).isOne();
        var replacement = documentService.replaceApproverStep(doc, rev, a, approver2A.getId(), "replace A", manager);
        assertThat(workTaskService.countOpenInbox(peer)).isOne();
        documentService.removeApproverStep(doc, rev, b, "remove B", manager);
        assertThat(workTaskService.countOpenInbox(peer)).isZero();
        assertThat(notificationService.unreadCount(peer)).isZero();
        assertThat(workTaskService.countOpenInbox(approver2A.getId())).isOne();
        documentService.decideApprovalStep(doc, rev, replacement.externalId(), true, "ok", approver2A.getId());
        assertThat(documentService.listRevisions(doc, author).getFirst().status()).isEqualTo("APPROVED");
        assertThatThrownBy(() -> documentService.publishRevision(doc, rev, null, author))
                .isInstanceOf(AccessDeniedException.class);
        documentService.publishRevision(doc, rev, null, manager);
        assertThat(workTaskService.countOpenInbox(peer)).isZero();
    }

    @BeforeEach
    void setUp() {
        int seq = TestData.nextSequence();
        Role adminRole = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> {
                    Role r = new Role();
                    r.setRoleName(FixedRole.ADMIN.roleName());
                    return roleRepository.save(r);
                });

        Role authorRole = createRoleWithPermissions("IMS_AUTHOR_" + seq, EnumSet.of(
                PermissionEnum.IMS_DASHBOARD_PAGE,
                PermissionEnum.IMS_INBOX_PAGE,
                PermissionEnum.IMS_APPROVED_DOCS_PAGE,
                PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT,
                PermissionEnum.IMS_AUDIT_MANAGE,
                PermissionEnum.IMS_DOCUMENT_PAGE
        ));

        Role imsManagerRole = createRoleWithPermissions("IMS_MGR_" + seq, EnumSet.of(
                PermissionEnum.IMS_DASHBOARD_PAGE,
                PermissionEnum.IMS_INBOX_PAGE,
                PermissionEnum.IMS_APPROVED_DOCS_PAGE,
                PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT,
                PermissionEnum.IMS_DOCUMENT_PAGE,
                PermissionEnum.IMS_DOCUMENT_MANAGE,
                PermissionEnum.IMS_DOCUMENT_PUBLISH
        ));

        admin = TestData.user();
        admin.setRoles(Set.of(adminRole));
        userRepository.save(admin);

        imsRootId = appSettingService.createAndSelectImsRootFolder("IMS_ROOT_" + seq, admin.getId());
        unit = orgUnitService.create("PRD" + seq, "تولید_" + seq, null, admin.getId());

        regularAuthor = TestData.user();
        regularAuthor.setRoles(Set.of(authorRole));
        regularAuthor.setOrgUnitId(unit.id());
        userRepository.save(regularAuthor);

        imsManager1 = TestData.user();
        imsManager1.setRoles(Set.of(imsManagerRole));
        userRepository.save(imsManager1);

        imsManager2 = TestData.user();
        imsManager2.setRoles(Set.of(imsManagerRole));
        userRepository.save(imsManager2);

        approver1A = TestData.user();
        approver1A.setRoles(Set.of(authorRole));
        userRepository.save(approver1A);

        approver1B = TestData.user();
        approver1B.setRoles(Set.of(authorRole));
        userRepository.save(approver1B);

        approver2A = TestData.user();
        approver2A.setRoles(Set.of(authorRole));
        userRepository.save(approver2A);

        approver2B = TestData.user();
        approver2B.setRoles(Set.of(authorRole));
        userRepository.save(approver2B);

        entityManager.flush();
        entityManager.clear();
    }

    @Autowired private ImsAuditService audits;
    @Autowired private FileService files;

    @Autowired private ImsFormTemplateService templates;

    @Test
    @DisplayName("IMS coordination spans units and master data but excludes access grants and destructive settings")
    void coordinatorScopeAndAdministration() throws Exception {
        Role role = createRoleWithPermissions("COORD_" + TestData.nextSequence(), FixedRole.IMS_MANAGER.permissions());
        User manager = TestData.user();
        manager.setRoles(Set.of(role));
        userRepository.saveAndFlush(manager);
        var auth = user(principalOf(manager, FixedRole.IMS_MANAGER.permissions().toArray(PermissionEnum[]::new)));
        assertThat(documentService.selectableUnits(manager.getId(), true)).extracting(OrgUnitService.OrgUnitDTO::id)
                .contains(unit.id());
        mockMvc.perform(get("/settings/general").with(auth)).andExpect(status().isForbidden());
        mockMvc.perform(get("/ims/settings/org-units").with(auth)).andExpect(status().isOk());
        mockMvc.perform(post("/ims/settings/org-units").with(auth).with(csrf())
                .param("code", "OPS" + TestData.nextSequence()).param("name", "Operations"))
                .andExpect(status().is3xxRedirection());
        for (String path : List.of("/ims/settings/org-units/grants", "/ims/settings/holidays/1/delete",
                "/ims/settings/org-units/grants/1/delete")) {
            mockMvc.perform(post(path).with(auth).with(csrf()).param("roleId", role.getId().toString())
                    .param("orgUnitId", String.valueOf(unit.id())).param("verb", "READ"))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    @DisplayName("Default Word templates have their own protected folder and direct writes are denied even to admin")
    void wordTemplatesAreManaged() {
        var template = templates.createTemplate("TPL_" + TestData.nextSequence(), "فرم", null,
                "FR", null, unit.id(), null, admin.getId());
        var folder = folderRepository.findByParentIdAndNameIgnoreCase(imsRootId, "Word Templates").orElseThrow();
        assertThat(template.targetFolderId()).isEqualTo(folder.getId());
        var listing = explorer.contentOf(folder.getId(), 0, 20, admin.getId());
        assertThat(listing.writable()).isFalse();
        assertThat(listing.manageable()).isFalse();
        assertThat(listing.changeable()).isFalse();
        assertThat(listing.readable()).isTrue();
        var version = templates.listVersions(template.externalId(), admin.getId()).getFirst();
        templates.attachWordTemplate(version.externalId(), "form.docx",
                ImsContent.of(templates.generateStarterDocx(version.externalId(), admin.getId())), null, admin.getId());
        var access = folderAccessService.accessFor(admin.getId());
        assertThatThrownBy(() -> folderAccessService.requireWriteAccess(access, folder))
                .isInstanceOf(AccessDeniedException.class);
        // The IMS's own top folder too, whose parent is outside it (issue 111).
        assertThatThrownBy(() -> folderAccessService.requireChangeAccess(access, folderRepository.findById(imsRootId).orElseThrow()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> folderAccessService.requireWriteAccess(access, folderRepository.findById(imsRootId).orElseThrow()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("An audit manager can create a programme in their unit but cannot select an unrelated unit")
    void auditAndDocumentUnitsRespectMembership() {
        var other = orgUnitService.create("OTHER" + TestData.nextSequence(), "واحد دیگر", null, admin.getId());
        int user = regularAuthor.getId();
        assertThat(documentService.selectableUnits(user, true)).extracting(OrgUnitService.OrgUnitDTO::id)
                .contains(unit.id()).doesNotContain(other.id());
        assertThat(documentService.selectableUnits(user, false)).extracting(OrgUnitService.OrgUnitDTO::id)
                .contains(unit.id()).doesNotContain(other.id());
        audits.createProgramme(1405, "INTERNAL", "ممیزی داخلی", null, null, unit.id(), user,
                null, null, ImsConfidentiality.ORDINARY, user);
        assertThatThrownBy(() -> audits.createProgramme(1405, "INTERNAL", "ممیزی دیگر", null, null,
                other.id(), user, null, null, ImsConfidentiality.ORDINARY, user))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("A returned ANY stage closes peer tasks and preserves only the reviewer's decision in their history")
    void oneReturnEndsAnyStage() throws Exception {
        int author = regularAuthor.getId();
        int reviewer = approver1A.getId();
        int peer = approver1B.getId();
        var doc = documentService.createWithUpload("WI", null, "آزمون برگشت", unit.id(), "draft.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(docxTemplateEngine.createSimpleRtlDocx("عنوان", "نسخه", Map.of(), null, null)),
                12, ImsConfidentiality.ORDINARY, author);
        var rev = documentService.listRevisions(doc.externalId(), author).getFirst();
        assertThatThrownBy(() -> files.updateFileInfoDescription(doc.fileInfoId(), "ویرایش مستقیم", admin.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> files.deleteCompleteFileById(doc.fileInfoId(), admin.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> documentService.addRevision(doc.externalId(), null, "دوم", author))
                .isInstanceOf(InvalidDataException.class);
        assertThatThrownBy(() -> documentService.updateDraftRevision(doc.externalId(), rev.externalId(),
                null, "ویرایش", imsManager1.getId())).isInstanceOf(AccessDeniedException.class);
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), null, author);
        assertThatThrownBy(() -> documentService.updateDraftRevision(doc.externalId(), rev.externalId(),
                null, "ویرایش", imsManager1.getId())).isInstanceOf(AccessDeniedException.class);
        documentService.submitRevisionForReview(doc.externalId(), rev.externalId(), "SEQUENTIAL", List.of(
                new ImsControlledDocumentService.ApproverSpec(reviewer, "اول", 1, "ANY"),
                new ImsControlledDocumentService.ApproverSpec(peer, "دوم", 1, "ANY")
        ), imsManager1.getId());
        var step = documentService.listPendingApprovalsForUser(reviewer).getFirst();
        var other = documentService.listPendingApprovalsForUser(peer).getFirst();
        assertThat(notificationService.unreadCount(reviewer)).isPositive();
        mockMvc.perform(get("/ims/documents/{id}", doc.externalId())
                        .with(user(principalOf(approver1A, PermissionEnum.IMS_INBOX_PAGE))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("کارتابل فعلی")))
                .andExpect(content().string(not(containsString("SEND_TO_IMS_CHECK"))))
                .andExpect(content().string(not(containsString("/update-draft"))));
        assertThat(documentService.downloadRevision(doc.externalId(), rev.externalId(), false, reviewer).content().getContentAsByteArray())
                .isNotEmpty();
        assertThat(notificationService.unreadCount(reviewer)).isZero();
        assertThat(notificationService.unreadCount(peer)).isPositive();
        var stale = notificationService.listForUser(peer, true, 10).getFirst();
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), step.stepExternalId(), false, "اصلاح", reviewer);
        assertThat(notificationService.unreadCount(peer)).isZero();
        mockMvc.perform(post("/notifications/{id}/read", stale.externalId()).with(csrf())
                        .param("redirect", stale.linkUrl()).with(user(principalOf(approver1B, PermissionEnum.IMS_INBOX_PAGE))))
                .andExpect(redirectedUrl("/notifications"));
        assertThat(notificationService.listForUser(peer, false, 10)).isEmpty();
        mockMvc.perform(get("/ims/documents/{id}", doc.externalId())
                        .with(user(principalOf(approver1B, PermissionEnum.IMS_INBOX_PAGE))))
                .andExpect(redirectedUrl("/ims/inbox"));
        assertThat(documentService.listPendingApprovalsForUser(peer)).isEmpty();
        assertThat(workTaskService.countOpenInbox(peer)).isZero();
        assertThat(documentService.recentDecisions(reviewer)).extracting(ImsControlledDocumentService.Decision::status)
                .containsExactly("RETURNED");
        assertThat(documentService.recentDecisions(peer)).isEmpty();
        mockMvc.perform(get("/ims/inbox").with(user(principalOf(approver1A, PermissionEnum.IMS_INBOX_PAGE))))
                .andExpect(status().isOk()).andExpect(content().string(containsString(doc.externalId())));
        documentService.returnRevisionToDraft(doc.externalId(), rev.externalId(), "edit", imsManager1.getId());
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "fixed", author);
        var route = documentService.listRevisions(doc.externalId(), imsManager1.getId()).getFirst().previousRoute();
        assertThat(route).extracting(ImsControlledDocumentService.ApprovalStepDTO::approverUserId)
                .containsExactly(reviewer, peer);
        mockMvc.perform(get("/ims/documents/{id}", doc.externalId())
                        .with(user(principalOf(imsManager1, PermissionEnum.IMS_DOCUMENT_MANAGE, PermissionEnum.IMS_DOCUMENT_PAGE))))
                .andExpect(status().isOk()).andExpect(content().string(containsString("data-rule=\"ANY\"")));

        assertThatThrownBy(() -> documentService.decideApprovalStep(doc.externalId(), rev.externalId(),
                other.stepExternalId(), true, null, peer)).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("Full lifecycle: regular author uploads without DMS grant, DRAFT locks stages, ALL IMS managers get inbox+notifications, finalization closes pooled queue")
    void fullControlledDocumentLifecycleAcrossAuthorTwoImsManagersAndMultiApproverStages() throws Exception {
        // 1. Verify regularAuthor has ZERO DMS folder access on the IMS root folder (cannot browse in Explorer).
        Folder imsRoot = folderRepository.findById(imsRootId).orElseThrow();
        FolderAccess authorDmsAccess = folderAccessService.accessFor(regularAuthor.getId());
        assertThat(authorDmsAccess.canRead(imsRoot.getPath())).isFalse();
        assertThat(authorDmsAccess.canWrite(imsRoot.getPath())).isFalse();

        // 2. Regular author creates a DRAFT controlled document with Word upload (succeeds without DMS folder grant!).
        byte[] docxV1 = docxTemplateEngine.createSimpleRtlDocx("دستورالعمل تولید", "نسخه ۱", Map.of("واحد", "تولید"), null, null);
        ImsControlledDocumentService.ControlledDocumentDTO doc = documentService.createWithUpload(
                "WI", null, "دستورالعمل راه‌اندازی خط تولید", unit.id(),
                "prod-v1.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(docxV1),
                12, ImsConfidentiality.ORDINARY, regularAuthor.getId());
        ImsControlledDocumentService.RevisionDTO rev = documentService.listRevisions(doc.externalId(), regularAuthor.getId()).getFirst();
        assertThat(rev.status()).isEqualTo("DRAFT");

        // Regular author can replace draft file inside IMS folder without DMS folder grant!
        byte[] docxV1Edited = docxTemplateEngine.createSimpleRtlDocx("دستورالعمل تولید ویرایش شده", "نسخه ۱.۱", Map.of("واحد", "تولید"), null, null);
        documentService.updateDraftRevisionWithUpload(doc.externalId(), rev.externalId(), null,
                "prod-v1-edited.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(docxV1Edited),
                "اصلاح متن پیش‌نویس", regularAuthor.getId());

        var replaced = documentService.listRevisions(doc.externalId(), regularAuthor.getId());
        assertThat(replaced).hasSize(1);
        assertThat(replaced.getFirst().fileRef().fileInfoId()).isNotEqualTo(rev.fileRef().fileInfoId());
        assertThat(replaced.getFirst().fileRef().version()).isEqualTo(1);
        // 3. In DRAFT, NOBODY (not even IMS manager or ADMIN) may submit directly to IN_REVIEW!
        assertThatThrownBy(() -> documentService.submitRevisionForReview(
                doc.externalId(), rev.externalId(), "SEQUENTIAL",
                List.of(new ImsControlledDocumentService.ApproverSpec(approver1A.getId(), "فنی", 1, "ALL")),
                imsManager1.getId()))
                .isInstanceOf(BusinessException.class);

        // And the UI does NOT render the approval stage builder while in DRAFT (even for ADMIN)!
        mockMvc.perform(get("/ims/documents/{id}", doc.externalId())
                        .with(user(principalOf(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ارسال به کارتابل مسئول IMS")))
                .andExpect(content().string(not(containsString("شروع گردش تأیید"))));

        // 4. Author sends DRAFT -> PENDING_IMS_CHECK.
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "لطفاً بررسی و به گردش بیندازید", regularAuthor.getId());

        assertThat(workTaskService.countOpenInbox(admin.getId())).isZero();
        assertThat(notificationService.unreadCount(admin.getId())).isZero();
        // BOTH non-admin IMS managers (imsManager1 AND imsManager2) receive Notification + Task Inbox item!
        assertThat(notificationService.listForUser(imsManager1.getId(), false, 20)).isNotEmpty();
        assertThat(notificationService.listForUser(imsManager2.getId(), false, 20)).isNotEmpty();
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager1.getId()))
                .anyMatch(i -> i.kind().equals(ImsControlledDocumentService.TASK_KIND_IMS_CHECK)
                        && i.documentExternalId().equals(doc.externalId()));
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager2.getId()))
                .anyMatch(i -> i.kind().equals(ImsControlledDocumentService.TASK_KIND_IMS_CHECK)
                        && i.documentExternalId().equals(doc.externalId()));
        assertThat(workTaskService.countOpenInbox(imsManager1.getId())).isGreaterThanOrEqualTo(1);
        assertThat(workTaskService.countOpenInbox(imsManager2.getId())).isGreaterThanOrEqualTo(1);

        // In PENDING_IMS_CHECK, the multi-approver stage builder IS rendered for IMS manager!
        mockMvc.perform(get("/ims/documents/{id}", doc.externalId())
                        .with(user(principalOf(imsManager1, PermissionEnum.IMS_DOCUMENT_PAGE, PermissionEnum.IMS_DOCUMENT_MANAGE))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("شروع گردش تأیید")));

        // 5. imsManager1 returns to DRAFT with feedback -> disappears from BOTH managers' inboxes, enters author's inbox!
        documentService.returnRevisionToDraft(doc.externalId(), rev.externalId(), "بند ۲ درباره ایمنی تکمیل شود", imsManager1.getId());
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager1.getId())).isEmpty();
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager2.getId())).isEmpty();
        assertThat(documentService.listDocumentInboxItemsForUser(regularAuthor.getId()))
                .anyMatch(i -> i.kind().equals(ImsControlledDocumentService.TASK_KIND_DRAFT_REVISION));

        // 6. Author re-sends to PENDING_IMS_CHECK -> author's task closes, both managers see it again!
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "بند ۲ تکمیل شد", regularAuthor.getId());
        assertThat(documentService.listDocumentInboxItemsForUser(regularAuthor.getId())).isEmpty();
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager2.getId())).hasSize(1);

        // 7. imsManager2 starts 2-stage workflow: Stage 1 (approver1A & approver1B, ANY) -> Stage 2 (approver2A & approver2B, ALL).
        documentService.submitRevisionForReview(doc.externalId(), rev.externalId(), "SEQUENTIAL", List.of(
                new ImsControlledDocumentService.ApproverSpec(approver1A.getId(), "سرپرست ۱", 1, "ANY"),
                new ImsControlledDocumentService.ApproverSpec(approver1B.getId(), "سرپرست ۲", 1, "ANY"),
                new ImsControlledDocumentService.ApproverSpec(approver2A.getId(), "مدیر فنی", 2, "ALL"),
                new ImsControlledDocumentService.ApproverSpec(approver2B.getId(), "مدیر کیفیت", 2, "ALL")
        ), imsManager2.getId());

        // Pooled IMS-check tasks closed for BOTH IMS managers!
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager1.getId())).isEmpty();
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager2.getId())).isEmpty();

        // Stage 1 active, Stage 2 waiting
        var pending1A = documentService.listPendingApprovalsForUser(approver1A.getId());
        assertThat(pending1A).hasSize(1);
        assertThat(documentService.listPendingApprovalsForUser(approver2A.getId())).isEmpty();

        // approver1A approves -> Stage 1 completes (ANY), approver1B skipped, Stage 2 activates!
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), pending1A.getFirst().stepExternalId(),
                true, "تأیید مرحله ۱", approver1A.getId());
        assertThat(documentService.listPendingApprovalsForUser(approver1B.getId())).isEmpty();
        assertThat(notificationService.unreadCount(approver1B.getId())).isZero();
        var pending2A = documentService.listPendingApprovalsForUser(approver2A.getId());
        var pending2B = documentService.listPendingApprovalsForUser(approver2B.getId());
        assertThat(pending2A).hasSize(1);
        assertThat(pending2B).hasSize(1);

        // Both Stage 2 approvers approve -> status becomes APPROVED (NOT yet EFFECTIVE!) and enters BOTH IMS managers' inboxes!
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), pending2A.getFirst().stepExternalId(),
                true, "تأیید فنی", approver2A.getId());
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), pending2B.getFirst().stepExternalId(),
                true, "تأیید کیفیت", approver2B.getId());

        assertThat(documentService.listRevisions(doc.externalId(), imsManager1.getId()).getFirst().status()).isEqualTo("APPROVED");
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager1.getId()))
                .anyMatch(i -> i.kind().equals(ImsControlledDocumentService.TASK_KIND_FINALIZE));
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager2.getId()))
                .anyMatch(i -> i.kind().equals(ImsControlledDocumentService.TASK_KIND_FINALIZE));

        assertThat(workTaskService.countOpenInbox(approver2B.getId())).isZero();
        assertThat(workTaskService.countOpenInbox(admin.getId())).isZero();
        assertThat(notificationService.unreadCount(admin.getId())).isZero();
        mockMvc.perform(get("/ims/documents/{id}", doc.externalId())
                        .with(user(principalOf(approver2B, PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT, PermissionEnum.IMS_INBOX_PAGE))))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("action=\"/ims/documents/" + doc.externalId() + "/revisions\""))));
        assertThatThrownBy(() -> documentService.addRevision(doc.externalId(), null, "another", approver2B.getId()))
                .isInstanceOf(AccessDeniedException.class);

        // 8. imsManager1 finalizes (EFFECTIVE) -> closes pooled finalization tasks for BOTH IMS managers!
        documentService.publishRevision(doc.externalId(), rev.externalId(), null, false, imsManager1.getId());
        assertThat(documentService.listRevisions(doc.externalId(), imsManager1.getId()).getFirst().status()).isEqualTo("EFFECTIVE");
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager1.getId())).isEmpty();
        assertThat(documentService.listDocumentInboxItemsForUser(imsManager2.getId())).isEmpty();
    }

    @Test
    @DisplayName("Org unit member removal and supervisor removal work via IMS settings endpoints")
    void orgUnitRemoveMemberAndClearSupervisor() throws Exception {
        orgUnitService.update(unit.id(), unit.name(), imsManager1.getId(), true, admin.getId());
        orgUnitService.assignUserToUnit(regularAuthor.getId(), unit.id(), admin.getId());

        var before = orgUnitService.listAllWithMembers().stream()
                .filter(u -> u.id() == unit.id()).findFirst().orElseThrow();
        assertThat(before.supervisorUserId()).isEqualTo(imsManager1.getId());
        assertThat(before.members()).extracting(m -> m.id()).contains(regularAuthor.getId());

        mockMvc.perform(post("/ims/settings/org-units/remove-user")
                        .with(user(principalOf(admin, PermissionEnum.IMS_SETTINGS_MANAGE)))
                        .with(csrf())
                        .param("userId", String.valueOf(regularAuthor.getId())))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/ims/settings/org-units"));

        mockMvc.perform(post("/ims/settings/org-units/{id}/clear-supervisor", unit.id())
                        .with(user(principalOf(admin, PermissionEnum.IMS_SETTINGS_MANAGE)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/ims/settings/org-units"));

        var after = orgUnitService.listAllWithMembers().stream()
                .filter(u -> u.id() == unit.id()).findFirst().orElseThrow();
        assertThat(after.supervisorUserId()).isNull();
        assertThat(after.members()).extracting(m -> m.id()).doesNotContain(regularAuthor.getId());
    }

    @Test
    @DisplayName("The last approver cannot be removed - the review would be in nobody's inbox - but can be replaced")
    void lastApproverStays() {
        var sent = inReview("Last approver", List.of(spec(approver1A, 1), spec(approver1B, 1)));
        String first = documentService.listPendingApprovalsForUser(approver1A.getId()).getFirst().stepExternalId();
        String second = documentService.listPendingApprovalsForUser(approver1B.getId()).getFirst().stepExternalId();
        documentService.removeApproverStep(sent.doc(), sent.rev(), first, "not needed", imsManager1.getId());

        refusedWith("ims.error.lastApprover",
                () -> documentService.removeApproverStep(sent.doc(), sent.rev(), second, "nor this one", imsManager1.getId()));

        assertThat(documentService.listPendingApprovalsForUser(approver1B.getId())).hasSize(1);
        documentService.replaceApproverStep(sent.doc(), sent.rev(), second, approver2A.getId(), "on leave", imsManager1.getId());
        assertThat(workTaskService.countOpenInbox(approver2A.getId())).isOne();
        assertThat(workTaskService.countOpenInbox(approver1B.getId())).isZero();
    }

    @Test
    @DisplayName("An administrator deciding in an approver's place leaves them neither a task nor a live request")
    void decidedInTheirPlace() {
        for (boolean approved : new boolean[]{true, false}) {
            var sent = inReview("In place " + approved, List.of(spec(approver1A, 1)));
            assertThat(notificationService.unreadCount(approver1A.getId())).isOne();
            String step = documentService.listPendingApprovalsForUser(approver1A.getId()).getFirst().stepExternalId();
            documentService.decideApprovalStep(sent.doc(), sent.rev(), step, approved, "decided", admin.getId());

            assertThat(documentService.listPendingApprovalsForUser(approver1A.getId())).isEmpty();
            assertThat(workTaskService.countOpenInbox(approver1A.getId())).isZero();
            assertThat(notificationService.unreadCount(approver1A.getId())).isZero();
        }
    }

    @Test
    @DisplayName("Sending a returned draft again closes the author's task and the notification of the return")
    void returnIsSettledBySendingAgain() {
        var sent = inReview("Returned", List.of(spec(approver1A, 1)));
        int author = regularAuthor.getId();
        documentService.returnRevisionToDraft(sent.doc(), sent.rev(), "add chapter 2", imsManager1.getId());
        assertThat(workTaskService.countOpenInbox(author)).isOne();
        assertThat(notificationService.unreadCount(author)).isOne();

        documentService.sendDraftToImsCheck(sent.doc(), sent.rev(), null, author);

        assertThat(workTaskService.countOpenInbox(author)).isZero();
        assertThat(notificationService.unreadCount(author)).isZero();
    }

    @Test
    @DisplayName("An approval withdrawn takes its signed copy with it")
    void withdrawnApprovalHasNoSignedCopy() {
        var sent = inReview("Signed", List.of(spec(approver1A, 1)));
        approveAs(sent, approver1A);
        documentService.generateSignedDocx(sent.doc(), sent.rev(), imsManager1.getId());
        assertThat(documentService.listRevisions(sent.doc(), imsManager1.getId()).getFirst().signedFileRef()).isNotNull();

        documentService.returnRevisionToDraft(sent.doc(), sent.rev(), "one more change", imsManager1.getId());

        assertThat(documentService.listRevisions(sent.doc(), imsManager1.getId()).getFirst().signedFileRef()).isNull();
    }

    @Test
    @DisplayName("The managers are told when an awaited approver's account is disabled, and when a stage reaches one")
    void disabledApprover() {
        var sent = inReview("Disabled", List.of(spec(approver1A, 1), spec(approver2A, 2)));
        int manager = imsManager2.getId();
        long before = inactiveNotices(manager);

        // Not awaited yet: the second stage has not begun.
        userService.changeEnabled(approver2A.getId(), 0, admin.getId());
        assertThat(inactiveNotices(manager)).isEqualTo(before);
        entityManager.flush();
        approveAs(sent, approver1A);
        assertThat(inactiveNotices(manager)).isEqualTo(before + 1);

        var other = inReview("Disabled later", List.of(spec(approver1B, 1)));
        userService.changeEnabled(approver1B.getId(), 0, admin.getId());
        assertThat(inactiveNotices(manager)).isEqualTo(before + 2);
        assertThat(notificationService.listForUser(manager, true, 50)).anySatisfy(n -> {
            assertThat(n.kind().toString()).isEqualTo("SYSTEM");
            assertThat(n.linkUrl()).isEqualTo("/ims/documents/" + other.doc());
        });
    }

    @Test
    @DisplayName("A draft whose author has left is handed to another, who corrects it, replaces its file and sends it on")
    void draftIsHandedOver() throws Exception {
        var sent = draft("Handed over");
        documentService.sendDraftToImsCheck(sent.doc(), sent.rev(), null, regularAuthor.getId());
        documentService.returnRevisionToDraft(sent.doc(), sent.rev(), "fix the table", imsManager1.getId());
        User successor = author(unit.id());
        long before = inactiveNotices(imsManager2.getId());
        userService.changeEnabled(regularAuthor.getId(), 0, admin.getId());
        entityManager.flush();
        assertThat(inactiveNotices(imsManager2.getId())).isEqualTo(before + 1);
        assertThatThrownBy(() -> documentService.updateDraftRevision(sent.doc(), sent.rev(), null, "x", successor.getId()))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        String uri = "/ims/documents/" + sent.doc() + "/revisions/" + sent.rev() + "/hand-over";
        var manager = user(principalOf(imsManager1, PermissionEnum.IMS_DOCUMENT_PAGE, PermissionEnum.IMS_DOCUMENT_MANAGE));
        mockMvc.perform(get("/ims/documents/{id}", sent.doc()).with(manager)).andExpect(status().isOk())
                .andExpect(content().string(containsString(uri)))
                .andExpect(content().string(containsString("حساب نویسنده غیرفعال است")));
        mockMvc.perform(post(uri).with(csrf()).with(user(principalOf(successor, PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT)))
                .param("toUserId", String.valueOf(successor.getId())).param("reason", "mine")).andExpect(status().isForbidden());
        mockMvc.perform(post(uri).with(csrf()).with(manager).param("toUserId", String.valueOf(successor.getId()))
                .param("reason", "the author left")).andExpect(flash().attributeExists("imsSuccess"));
        entityManager.flush();
        entityManager.clear();

        // The task and what was to be corrected went with it, and the managers' warning is settled.
        assertThat(documentService.listDocumentInboxItemsForUser(regularAuthor.getId())).isEmpty();
        assertThat(documentService.listDocumentInboxItemsForUser(successor.getId())).singleElement()
                .satisfies(item -> assertThat(item.description()).isEqualTo("fix the table"));
        assertThat(notificationService.listForUser(imsManager2.getId(), false, 50))
                .filteredOn(n -> n.kind().toString().equals("SYSTEM")).allSatisfy(n -> assertThat(n.linkUrl()).isNull());
        mockMvc.perform(get("/ims/documents/{id}", sent.doc())
                        .with(user(principalOf(successor, PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT))))
                .andExpect(content().string(containsString("update-draft"))).andExpect(content().string(not(containsString(uri))));

        // The file the one before uploaded is the new author's to replace: it goes to the bin, not left beside the new one.
        int old = documentService.listRevisions(sent.doc(), successor.getId()).getFirst().fileRef().fileInfoId();
        documentService.updateDraftRevisionWithUpload(sent.doc(), sent.rev(), null, "two.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(docx("v2")), "corrected", successor.getId());
        entityManager.flush();
        assertThat(documentService.listRevisions(sent.doc(), successor.getId()).getFirst().fileRef().fileInfoId()).isNotEqualTo(old);
        assertThat(jdbc.queryForObject("SELECT f.path FROM file_info i JOIN folder f ON f.id = i.folder_id WHERE i.id = ?",
                String.class, old)).startsWith("/0/");
        documentService.sendDraftToImsCheck(sent.doc(), sent.rev(), null, successor.getId());
        assertThat(documentService.listDocumentInboxItemsForUser(successor.getId())).isEmpty();
    }

    @Test
    @DisplayName("A draft is handed only to somebody who can finish it, only while it is a draft, and only by a coordinator")
    void draftIsNotHandedToJustAnybody() {
        var sent = draft("Refused");
        int manager = imsManager1.getId();
        User successor = author(unit.id());
        refusedWith("ims.error.reasonRequired", () -> hand(sent, successor, " ", manager));
        refusedWith("ims.error.handOver.sameAuthor", () -> hand(sent, regularAuthor, "r", manager));
        // Holds the permission, in no unit of the document's.
        refusedWith("ims.error.handOver.noAccess", () -> hand(sent, approver1A, "r", manager));
        User reader = TestData.user();
        reader.setRoles(Set.of(createRoleWithPermissions("IMS_READER_" + TestData.nextSequence(),
                EnumSet.of(PermissionEnum.IMS_DOCUMENT_PAGE))));
        reader.setOrgUnitId(unit.id());
        userRepository.saveAndFlush(reader);
        refusedWith("ims.error.handOver.mayNotDraft", () -> hand(sent, reader, "r", manager));
        User gone = author(unit.id());
        userService.changeEnabled(gone.getId(), 0, admin.getId());
        entityManager.flush();
        refusedWith("ims.error.handOver.inactive", () -> hand(sent, gone, "r", manager));
        assertThatThrownBy(() -> hand(sent, successor, "r", regularAuthor.getId()))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        documentService.sendDraftToImsCheck(sent.doc(), sent.rev(), null, regularAuthor.getId());
        refusedWith("ims.error.handOver.notDraft", () -> hand(sent, successor, "r", manager));

        // Returned to an author whose account was disabled meanwhile: the managers are told then.
        userService.changeEnabled(regularAuthor.getId(), 0, admin.getId());
        entityManager.flush();
        long before = inactiveNotices(imsManager2.getId());
        documentService.returnRevisionToDraft(sent.doc(), sent.rev(), "again", manager);
        assertThat(inactiveNotices(imsManager2.getId())).isEqualTo(before + 1);
        hand(sent, successor, "r", manager);
        assertThat(documentService.listRevisions(sent.doc(), successor.getId()).getFirst().author()).isTrue();
    }

    @Test
    @DisplayName("With no IMS manager at all, the administrators are told of a draft that waits")
    void nobodyToCheck() {
        for (User manager : List.of(imsManager1, imsManager2)) {
            userService.changeEnabled(manager.getId(), 0, admin.getId());
        }
        // Whoever else a seeded role made a manager would be asked first.
        for (int id : userRepository.findActiveUserIdsWithPermission(PermissionEnum.IMS_DOCUMENT_MANAGE, "ADMIN")) {
            userService.changeEnabled(id, 0, admin.getId());
        }
        for (int id : userRepository.findActiveUserIdsWithPermission(PermissionEnum.IMS_DOCUMENT_PUBLISH, "ADMIN")) {
            userService.changeEnabled(id, 0, admin.getId());
        }
        entityManager.flush();
        var draft = draft("Nobody");
        documentService.sendDraftToImsCheck(draft.doc(), draft.rev(), null, regularAuthor.getId());

        assertThat(notificationService.listForUser(admin.getId(), true, 10)).singleElement()
                .satisfies(n -> assertThat(n.linkUrl()).isEqualTo("/ims/documents/" + draft.doc()));
    }

    @Test
    @DisplayName("A date still to come is refused for what is in force at once, and a withdrawn document is not withdrawn again")
    void datesAndObsolescence() {
        var sent = inReview("Dates", List.of(spec(approver1A, 1)));
        approveAs(sent, approver1A);
        var today = java.time.LocalDate.now();
        refusedWith("ims.error.futureEffectiveDate",
                () -> documentService.publishRevision(sent.doc(), sent.rev(), today.plusDays(2), imsManager1.getId()));
        documentService.publishRevision(sent.doc(), sent.rev(), today.minusDays(3), imsManager1.getId());
        refusedWith("ims.error.futureEffectiveDate", () -> legacy("OLD-1", "Rev-01", today.plusDays(2)));

        documentService.markObsolete(sent.doc(), "replaced by another", imsManager1.getId());
        refusedWith("ims.error.alreadyObsolete",
                () -> documentService.markObsolete(sent.doc(), "again", imsManager1.getId()));
    }

    @Test
    @DisplayName("The revision after a legacy Rev-05 is Rev-06; a label with no one number starts at the beginning")
    void legacyNumbersGoOn() {
        for (var expected : Map.of("Rev-05", "Rev-06", "ویرایش ۳", "Rev-04", "1402-05", "Rev-02").entrySet()) {
            var doc = legacy("LEG-" + TestData.nextSequence(), expected.getKey(), null);
            assertThat(documentService.addRevision(doc.externalId(), null, "next", admin.getId()).revisionLabel())
                    .isEqualTo(expected.getValue());
        }
    }

    @Test
    @DisplayName("Who may only submit drafts opens the page of their own; who may only read the inbox decides from it")
    void narrowRolesFinishTheirPart() throws Exception {
        var sent = inReview("Narrow", List.of(spec(approver1A, 1)));
        mockMvc.perform(get("/ims/documents/{id}", sent.doc())
                        .with(user(principalOf(regularAuthor, PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT))))
                .andExpect(status().isOk());
        String step = documentService.listPendingApprovalsForUser(approver1A.getId()).getFirst().stepExternalId();
        String decide = "/ims/documents/" + sent.doc() + "/revisions/" + sent.rev() + "/approvers/" + step + "/decide";
        // Another reader of an inbox is not the approver.
        mockMvc.perform(post(decide).with(csrf()).param("approved", "true")
                .with(user(principalOf(approver1B, PermissionEnum.IMS_INBOX_PAGE))));
        assertThat(documentService.listPendingApprovalsForUser(approver1A.getId())).hasSize(1);
        mockMvc.perform(post(decide).with(csrf()).param("approved", "true")
                        .with(user(principalOf(approver1A, PermissionEnum.IMS_INBOX_PAGE))))
                .andExpect(status().is3xxRedirection());
        assertThat(documentService.listRevisions(sent.doc(), imsManager1.getId()).getFirst().status()).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("A task's refusal is a message on the page, its state is in Persian, and no work goes to a disabled account")
    void taskRefusalsAndLabels() throws Exception {
        int executor = regularAuthor.getId();
        var task = workTaskService.createTask("CAPA_CASE", 124, unit.id(), "CAPA_ACTION", "Own action",
                "Personal task", executor, null, null, null, null, admin.getId());
        var auth = user(principalOf(regularAuthor, PermissionEnum.IMS_INBOX_PAGE, PermissionEnum.IMS_TASK_ACTION,
                PermissionEnum.IMS_DASHBOARD_PAGE));
        String uri = "/ims/tasks/" + task.externalId();
        mockMvc.perform(get("/ims/inbox").with(auth)).andExpect(content().string(containsString(">باز<")))
                .andExpect(content().string(not(containsString(">OPEN<"))));
        mockMvc.perform(get("/ims").with(auth)).andExpect(status().isOk())
                .andExpect(content().string(containsString("/ims/inbox?task=" + task.externalId())));

        userService.changeEnabled(approver2B.getId(), 0, admin.getId());
        entityManager.flush();
        mockMvc.perform(post(uri + "/delegate").with(csrf()).with(auth).param("toUserId", String.valueOf(approver2B.getId())))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("imsError"));
        mockMvc.perform(post(uri + "/extend").with(csrf()).with(auth).param("newDueDate", "soon").param("reason", "x"))
                .andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("imsError"));

        long before = notificationService.unreadCount(admin.getId());
        mockMvc.perform(post(uri + "/submit").with(csrf()).with(auth)).andExpect(flash().attributeExists("imsSuccess"));
        // No verifier was named: whoever gave the work hears that it is done.
        assertThat(notificationService.unreadCount(admin.getId())).isEqualTo(before + 1);
        for (String again : List.of("/submit", "/start")) {
            mockMvc.perform(post(uri + again).with(csrf()).with(auth))
                    .andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("imsError"));
        }
    }

    @Test
    @DisplayName("The files of a superseded and of a withdrawn revision are found, and labelled; one in force is not")
    void obsoleteFilesAreLabelled() throws Exception {
        String token = "منسوخی" + TestData.nextSequence();
        var sent = inReview(token, List.of(spec(approver1A, 1)));
        approveAs(sent, approver1A);
        documentService.publishRevision(sent.doc(), sent.rev(), null, true, imsManager1.getId());
        var first = documentService.listRevisions(sent.doc(), imsManager1.getId()).getFirst();
        String code = documentService.openDocument(sent.doc(), imsManager1.getId()).orElseThrow().code();
        entityManager.flush();
        entityManager.clear();
        assertThat(labels(code)).hasSize(2).containsEntry(first.fileRef().fileInfoId(), false)
                .containsEntry(first.signedFileRef().fileInfoId(), false);

        // The second revision takes its place: the first one's file and signed copy both fall out of force.
        var second = documentService.addRevisionWithUpload(sent.doc(), "two.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(docx("v2")), "second", regularAuthor.getId());
        entityManager.flush();
        assertThat(labels(code)).containsEntry(first.fileRef().fileInfoId(), false);
        var next = new Sent(sent.doc(), second.externalId());
        documentService.sendDraftToImsCheck(next.doc(), next.rev(), null, regularAuthor.getId());
        documentService.submitRevisionForReview(next.doc(), next.rev(), List.of(spec(approver1A, 1)), imsManager1.getId());
        approveAs(next, approver1A);
        documentService.publishRevision(next.doc(), next.rev(), null, imsManager1.getId());
        entityManager.flush();
        entityManager.clear();
        assertThat(labels(code)).hasSize(3)
                .containsEntry(first.fileRef().fileInfoId(), true)
                .containsEntry(first.signedFileRef().fileInfoId(), true)
                .containsEntry(second.fileRef().fileInfoId(), false);

        documentService.markObsolete(sent.doc(), "withdrawn", imsManager1.getId());
        entityManager.flush();
        entityManager.clear();
        assertThat(labels(code).values()).containsOnly(true);

        var asAdmin = user(principalOf(admin, PermissionEnum.ADMIN));
        assertThat(files.getPageFileInfo(10, 0, code, admin.getId()).content()).hasSize(3).allMatch(f -> f.isObsolete());
        assertThat(tree.search(code, admin.getId())).hasSize(3).allMatch(hit -> hit.isObsolete());
        mockMvc.perform(get("/files/file-info").param("search", code).with(asAdmin)).andExpect(status().isOk())
                .andExpect(content().string(containsString("history-gone")));
        mockMvc.perform(get("/files/file-info/{id}", first.fileRef().fileInfoId()).with(asAdmin)).andExpect(status().isOk())
                .andExpect(content().string(containsString("history-gone")));
    }

    @Test
    @DisplayName("A file another revision still uses is not labelled, whatever became of the first")
    void fileStillInUseIsNotLabelled() {
        var sent = inReview("Shared", List.of(spec(approver1A, 1)));
        approveAs(sent, approver1A);
        documentService.publishRevision(sent.doc(), sent.rev(), null, imsManager1.getId());
        int details = documentService.listRevisions(sent.doc(), imsManager1.getId()).getFirst().fileRef().fileDetailsId();
        var other = documentService.addRevision(sent.doc(), details, "same file", admin.getId());
        assertThat(other.fileRef().fileDetailsId()).isEqualTo(details);
        entityManager.flush();
        jdbc.update("UPDATE ims_document_revision SET status = 'SUPERSEDED' WHERE external_id = ?", sent.rev());
        assertThat(obsoleteRevisions.amongRevisions(List.of(details))).isEmpty();
        jdbc.update("UPDATE ims_document_revision SET status = 'OBSOLETE' WHERE external_id = ?", other.externalId());
        assertThat(obsoleteRevisions.amongRevisions(List.of(details))).containsExactly(details);
    }

    @Test
    @DisplayName("Documents are listed newest first unless asked otherwise, and the pager keeps what was chosen")
    void documentOrderAndPager() throws Exception {
        String token = "ORD" + TestData.nextSequence();
        var a = draft(token + " ب").doc();
        var b = draft(token + " پ").doc();
        var c = draft(token + " آ").doc();
        assertThat(documentOrder(token, null)).containsExactly(c, b, a);
        assertThat(documentOrder(token, "oldest")).containsExactly(a, b, c);
        assertThat(documentOrder(token, "code")).containsExactly(a, b, c);
        assertThat(documentOrder(token, "title")).containsExactly(c, a, b);
        assertThat(documentOrder(token, "nonsense")).containsExactly(c, b, a);

        mockMvc.perform(get("/ims/documents").param("q", token).param("status", "DRAFT").param("sort", "oldest")
                        .param("unitId", String.valueOf(unit.id())).param("size", "1")
                        .with(user(principalOf(imsManager1, PermissionEnum.IMS_DOCUMENT_PAGE))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("page=2&amp;size=1&amp;status=DRAFT&amp;unitId=" + unit.id() + "&amp;sort=oldest")));
    }

    private List<String> documentOrder(String token, String sort) throws Exception {
        var request = get("/ims/documents").param("q", token)
                .with(user(principalOf(imsManager1, PermissionEnum.IMS_DOCUMENT_PAGE)));
        if (sort != null) {
            request.param("sort", sort);
        }
        @SuppressWarnings("unchecked")
        var shown = (List<ImsControlledDocumentService.ControlledDocumentDTO>) mockMvc.perform(request)
                .andExpect(status().isOk()).andReturn().getModelAndView().getModel().get("documents");
        return shown.stream().map(ImsControlledDocumentService.ControlledDocumentDTO::externalId).toList();
    }

    /** What the explorer's search says of the files of this code: the file's id, and whether it is labelled. */
    private Map<Integer, Boolean> labels(String code) {
        return explorer.search(code, null, 0, 50, admin.getId()).hits().stream()
                .collect(java.util.stream.Collectors.toMap(hit -> hit.file().id(), hit -> hit.file().obsolete()));
    }

    private record Sent(String doc, String rev) {}

    private byte[] docx(String text) {
        return docxTemplateEngine.createSimpleRtlDocx("Test", text, Map.of(), null, null);
    }

    private Sent draft(String title) {
        var doc = documentService.createWithUpload("WI", null, title, unit.id(), "one.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(docx("v1")), 12, ImsConfidentiality.ORDINARY, regularAuthor.getId());
        return new Sent(doc.externalId(),
                documentService.listRevisions(doc.externalId(), regularAuthor.getId()).getFirst().externalId());
    }

    private void hand(Sent sent, User to, String reason, int by) {
        documentService.handOverDraft(sent.doc(), sent.rev(), to.getId(), reason, by);
    }

    private User author(int unitId) {
        User person = TestData.user();
        person.setRoles(Set.of(roleRepository.findById(regularAuthor.getRoles().iterator().next().getId()).orElseThrow()));
        person.setOrgUnitId(unitId);
        return userRepository.saveAndFlush(person);
    }

    private Sent inReview(String title, List<ImsControlledDocumentService.ApproverSpec> route) {
        Sent sent = draft(title);
        documentService.sendDraftToImsCheck(sent.doc(), sent.rev(), null, regularAuthor.getId());
        documentService.submitRevisionForReview(sent.doc(), sent.rev(), route, imsManager1.getId());
        return sent;
    }

    private static ImsControlledDocumentService.ApproverSpec spec(User approver, int stage) {
        return new ImsControlledDocumentService.ApproverSpec(approver.getId(), "stage " + stage, stage, "ALL");
    }

    private void approveAs(Sent sent, User approver) {
        String step = documentService.listPendingApprovalsForUser(approver.getId()).stream()
                .filter(p -> p.revisionExternalId().equals(sent.rev())).findFirst().orElseThrow().stepExternalId();
        documentService.decideApprovalStep(sent.doc(), sent.rev(), step, true, "ok", approver.getId());
    }

    private ImsControlledDocumentService.ControlledDocumentDTO legacy(String code, String label, java.time.LocalDate from) {
        return documentService.registerLegacyEffectiveDocument("WI", code, "Legacy", unit.id(), label, from, 12,
                ImsConfidentiality.ORDINARY, "old.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(docx("old")), admin.getId());
    }

    private long inactiveNotices(int userId) {
        return notificationService.listForUser(userId, false, 200).stream()
                .filter(n -> n.kind().toString().equals("SYSTEM")).count();
    }

    private static void refusedWith(String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InvalidDataException.class,
                e -> assertThat(e.getMessageCode()).contains(code));
    }

    private Role createRoleWithPermissions(String name, Set<PermissionEnum> perms) {
        Role role = new Role();
        role.setRoleName(name);
        Set<Permission> entities = new HashSet<>();
        for (PermissionEnum pe : perms) {
            Permission p = permissionRepository.findByPermissionName(pe).orElseGet(() -> {
                Permission np = new Permission();
                np.setPermissionName(pe);
                return permissionRepository.save(np);
            });
            entities.add(p);
        }
        role.setPermissions(entities);
        return roleRepository.save(role);
    }

    private static UserDetailsImpl principalOf(User u, PermissionEnum... perms) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(u.getId());
        principal.setUsername(u.getUsername());
        principal.setPassword("irrelevant");
        principal.setEnabled(u.getEnabled());
        principal.setState(0);
        principal.setLoginType(u.getLoginType());
        principal.setPermissions(List.of(perms));
        return principal;
    }
}

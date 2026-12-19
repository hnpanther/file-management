package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.FixedRole;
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
    @Autowired private ImsControlledDocumentService documentService;
    @Autowired private OrgUnitService orgUnitService;
    @Autowired private AppSettingService appSettingService;
    @Autowired private FolderAccessService folderAccessService;
    @Autowired private FolderRepository folderRepository;
    @Autowired private DocxTemplateEngine docxTemplateEngine;
    @Autowired private WorkTaskService workTaskService;
    @Autowired private NotificationService notificationService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private EntityManager entityManager;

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
                "prod-v1.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, docxV1,
                12, ImsConfidentiality.ORDINARY, regularAuthor.getId());
        ImsControlledDocumentService.RevisionDTO rev = documentService.listRevisions(doc.externalId(), regularAuthor.getId()).getFirst();
        assertThat(rev.status()).isEqualTo("DRAFT");

        // Regular author can replace draft file inside IMS folder without DMS folder grant!
        byte[] docxV1Edited = docxTemplateEngine.createSimpleRtlDocx("دستورالعمل تولید ویرایش شده", "نسخه ۱.۱", Map.of("واحد", "تولید"), null, null);
        documentService.updateDraftRevisionWithUpload(doc.externalId(), rev.externalId(), null,
                "prod-v1-edited.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, docxV1Edited,
                "اصلاح متن پیش‌نویس", regularAuthor.getId());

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
                .andExpect(content().string(not(containsString("شروع چرخه تأیید (ارسال به IN_REVIEW)"))));

        // 4. Author sends DRAFT -> PENDING_IMS_CHECK.
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "لطفاً بررسی و به گردش بیندازید", regularAuthor.getId());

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
                .andExpect(content().string(containsString("شروع چرخه تأیید (ارسال به IN_REVIEW)")));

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

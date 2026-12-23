package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.ims.port.ImsContent;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.domain.DocxTemplateEngine;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Comprehensive integration tests covering V3.29 IMS & Notification enhancements:
 * <ul>
 *   <li>Mandatory IMS root folder validation & next-code preview</li>
 *   <li>Hierarchical org-unit DMS folders, unit supervisors, and member listing</li>
 *   <li>Draft IMS files hidden from DMS search until published EFFECTIVE, plus draft file replacement</li>
 *   <li>Multi-stage SEQUENTIAL approval with per-stage ANY/ALL rules, WAITING/SKIPPED statuses,
 *       zero duplicate notifications, and accurate top-bar open-task counters</li>
 *   <li>Pre-coded legacy document direct upload & Approved IMS Documents library for unit members</li>
 *   <li>Default USER role IMS access, personnel-code user search, direct audit evidence upload,
 *       user notification webhook delivery, and list search/pagination</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@org.springframework.test.context.TestPropertySource(properties = "filemanagement.webhooks.allowed-hosts=127.0.0.1")
class ImsV329EnhancementsTest extends DatabaseSupport {

    @Autowired
    private com.hnp.filemanagement.notification.domain.NotificationWebhookDispatcher notificationWebhookDispatcher;
    @Autowired
    private com.hnp.filemanagement.notification.persistence.UserNotificationPreferenceRepository preferenceRepository;

    @Autowired private MockMvc mockMvc;
    @Autowired private AppSettingService appSettingService;
    @Autowired private FolderRepository folderRepository;
    @Autowired private FileInfoRepository fileInfoRepository;
    @Autowired private OrgUnitService orgUnitService;
    @Autowired private ImsControlledDocumentService documentService;
    @Autowired private ImsAuditService auditService;
    @Autowired private ImsRecordEventService eventService;
    @Autowired private DocxTemplateEngine docxTemplateEngine;
    @Autowired private NotificationService notificationService;
    @Autowired private WorkTaskService workTaskService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;

    private User admin;
    private User stage1A;
    private User stage1B;
    private User stage2A;
    private User stage2B;
    private User otherUnitMember;
    private String suffix;

    @BeforeEach
    void setUp() {
        suffix = String.valueOf(TestData.nextSequence());
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));

        admin = saveUser("v329adm_" + suffix, "مدیر", "سامانه", 100000 + TestData.nextSequence(), adminRole);
        stage1A = saveUser("v329s1a_" + suffix, "علی", "سلجوقی", 401000 + TestData.nextSequence(), null);
        stage1B = saveUser("v329s1b_" + suffix, "رضا", "محمدی", 402000 + TestData.nextSequence(), null);
        stage2A = saveUser("v329s2a_" + suffix, "سارا", "کریمی", 403000 + TestData.nextSequence(), null);
        stage2B = saveUser("v329s2b_" + suffix, "مریم", "احمدی", 404000 + TestData.nextSequence(), null);
        otherUnitMember = saveUser("v329oth_" + suffix, "حسین", "نادری", 405000 + TestData.nextSequence(), null);
    }

    @Test
    @DisplayName("Missing IMS root folder fails cleanly; setting it creates hierarchical org-unit folders with supervisor and members")
    void hierarchicalOrgUnitFoldersSupervisorsAndNextCodePreview() throws Exception {
        OrgUnitService.OrgUnitDTO eng = orgUnitService.create("ENG" + suffix, "مهندسی", null, stage1A.getId(), admin.getId());

        // Without IMS root folder configured, creating a document without explicit folder fails with clear code
        assertThatThrownBy(() -> documentService.createWithUpload(
                "WI", null, "سند بدون پوشه", eng.id(), "draft.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(sampleDocx("بدون پوشه")), 12,
                ImsConfidentiality.ORDINARY, admin.getId()))
                .isInstanceOf(InvalidDataException.class)
                .satisfies(ex -> assertThat(((InvalidDataException) ex).getMessageCode())
                        .contains("ims.error.imsRootFolderNotConfigured"));

        // Configure IMS root folder, then create parent + child org units -> nested DMS folders appear automatically!
        int imsRootId = appSettingService.createAndSelectImsRootFolder("IMS_HIER_" + suffix, admin.getId());
        OrgUnitService.OrgUnitDTO ops = orgUnitService.create("OPS" + suffix, "بهره‌برداری_" + suffix, null, stage1A.getId(), admin.getId());
        OrgUnitService.OrgUnitDTO mnt = orgUnitService.create("MNT" + suffix, "تعمیرات_" + suffix, ops.id(), stage1B.getId(), admin.getId());
        orgUnitService.assignUserToUnit(stage1A.getId(), mnt.id(), admin.getId());
        orgUnitService.assignUserToUnit(stage1B.getId(), mnt.id(), admin.getId());

        Folder opsFolder = folderRepository.findByParentIdAndNameIgnoreCase(imsRootId, "بهره‌برداری_" + suffix).orElseThrow();
        Folder mntFolder = folderRepository.findByParentIdAndNameIgnoreCase(opsFolder.getId(), "تعمیرات_" + suffix).orElseThrow();
        assertThat(mntFolder.getParent().getId()).isEqualTo(opsFolder.getId());

        // Supervisor and members are reported by listAllWithMembers()
        OrgUnitService.OrgUnitDetailDTO mntDetail = orgUnitService.listAllWithMembers().stream()
                .filter(u -> u.id() == mnt.id()).findFirst().orElseThrow();
        assertThat(mntDetail.supervisorUserId()).isEqualTo(stage1B.getId());
        assertThat(mntDetail.members()).extracting(u -> u.id())
                .containsExactlyInAnyOrder(stage1A.getId(), stage1B.getId());

        // Next-code preview endpoint works without consuming sequence
        String expectedPreview = documentService.peekNextCode("WI", mnt.id());
        assertThat(expectedPreview).startsWith("WI-MNT" + suffix + "-");
        mockMvc.perform(get("/ims/documents/next-code")
                        .param("documentType", "WI")
                        .param("ownerUnitId", String.valueOf(mnt.id()))
                        .with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nextCode").value(expectedPreview));
        // Second peek returns the exact same code (did not increment)
        assertThat(documentService.peekNextCode("WI", mnt.id())).isEqualTo(expectedPreview);
    }

    @Test
    @DisplayName("Replacing a linked draft preserves the original document and its revision")
    void replacingLinkedDraftPreservesItsSource() {
        int actor = admin.getId();
        appSettingService.createAndSelectImsRootFolder("IMS_LINK_" + suffix, actor);
        var unit = orgUnitService.create("LINK" + suffix, "Unit " + suffix, null, actor);
        var source = documentService.createWithUpload("PR", null, "Source", unit.id(), "original.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(sampleDocx("original")), 12, ImsConfidentiality.ORDINARY, actor);
        var original = documentService.listRevisions(source.externalId(), actor).getFirst().fileRef();
        var linked = documentService.create("WI", null, "Linked", unit.id(), null, original.fileInfoId(),
                original.fileDetailsId(), 12, ImsConfidentiality.ORDINARY, actor);
        var revision = documentService.listRevisions(linked.externalId(), actor).getFirst();
        documentService.updateDraftRevisionWithUpload(linked.externalId(), revision.externalId(), null,
                "replacement.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(sampleDocx("new")), "Update", actor);
        var after = documentService.listRevisions(source.externalId(), actor).getFirst().fileRef();
        assertThat(after.accessible()).isTrue();
        assertThat(after.fileDetailsId()).isEqualTo(original.fileDetailsId());
        assertThat(documentService.listRevisions(linked.externalId(), actor).getFirst().fileRef().fileInfoId())
                .isNotEqualTo(original.fileInfoId());
    }

    @Test
    @DisplayName("A shared source cannot be trashed or silently versioned when a draft name is reused")
    void sharedSourcePreventsDestructiveReplacement() {
        int actor = admin.getId();
        appSettingService.createAndSelectImsRootFolder("IMS_SHARED_" + suffix, actor);
        var unit = orgUnitService.create("SRC" + suffix, "Unit " + suffix, null, actor);
        var source = documentService.createWithUpload("PR", null, "Source", unit.id(), "original.docx",
                DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(sampleDocx("original")), 12, ImsConfidentiality.ORDINARY, actor);
        var rev = documentService.listRevisions(source.externalId(), actor).getFirst();
        var original = rev.fileRef();
        documentService.create("WI", null, "Linked", unit.id(), null, original.fileInfoId(),
                original.fileDetailsId(), 12, ImsConfidentiality.ORDINARY, actor);
        assertThatThrownBy(() -> documentService.updateDraftRevisionWithUpload(source.externalId(),
                rev.externalId(), null, "changed.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(sampleDocx("changed")), "Change", actor)).isInstanceOf(DuplicateResourceException.class);
        var file = fileInfoRepository.findByIdWithFolderAndCreator(original.fileInfoId()).orElseThrow();
        assertThat(file.getFolder().getPath()).doesNotStartWith("/0/");
        assertThat(file.getLastVersion()).isEqualTo(original.version());
    }

    @Test
    @DisplayName("An initial revision without a parent cannot skip the DMS read check")
    void rejectsUnverifiedInitialRevision() {
        int actor = admin.getId();
        appSettingService.createAndSelectImsRootFolder("IMS_REF_" + suffix, actor);
        var unit = orgUnitService.create("REF" + suffix, "Unit " + suffix, null, actor);
        assertThatThrownBy(() -> documentService.create("WI", null, "Incomplete link", unit.id(), null,
                null, 123, 12, ImsConfidentiality.ORDINARY, actor))
                .isInstanceOf(InvalidDataException.class).hasMessageContaining("parent file");
    }

    @Test
    @DisplayName("Draft IMS files are hidden from DMS search, draft replacement bins old file, and publishing reveals in DMS search")
    void draftHiddenFromDmsSearchAndDraftReplacement() {
        appSettingService.createAndSelectImsRootFolder("IMS_HIDE_" + suffix, admin.getId());
        OrgUnitService.OrgUnitDTO qa = orgUnitService.create("QA" + suffix, "کیفیت_" + suffix, null, admin.getId());

        // Upload draft directly -> stored in unit folder with search_hidden = true
        ImsControlledDocumentService.ControlledDocumentDTO doc = documentService.createWithUpload(
                "PR", null, "روش اجرایی مخفی در پیش‌نویس", qa.id(),
                "secret-draft.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(sampleDocx("نسخه ۱")),
                12, ImsConfidentiality.ORDINARY, admin.getId());

        String codeKey = SearchKey.forSearch(doc.code());
        assertThat(fileInfoRepository.search(codeKey, PageRequest.of(0, 10)).getContent()).isEmpty();

        // Replace draft file with v2 -> old draft file moved to trash, new draft file still hidden, history recorded
        ImsControlledDocumentService.RevisionDTO rev1 = documentService.listRevisions(doc.externalId(), admin.getId()).getFirst();
        Integer oldFileInfoId = rev1.fileRef().fileInfoId();
        documentService.updateDraftRevisionWithUpload(
                doc.externalId(), rev1.externalId(), "روش اجرایی ویرایش‌شده",
                "updated-draft.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(sampleDocx("نسخه ۲")),
                "جایگزینی فایل پیش‌نویس اولیه", admin.getId());

        // Old draft file is now in the Recycle Bin (/0/...)
        assertThat(fileInfoRepository.findByIdWithFolderAndCreator(oldFileInfoId).orElseThrow()
                .getFolder().getPath()).startsWith("/0/");
        // Replacement draft is still hidden from DMS search!
        assertThat(fileInfoRepository.search(codeKey, PageRequest.of(0, 10)).getContent()).isEmpty();
        assertThat(eventService.historyOf(ImsControlledDocumentService.SUBJECT_TYPE, doc.id()))
                .anyMatch(ev -> "UPDATE_DRAFT_REVISION".equals(ev.command()));

        // Approve & publish EFFECTIVE -> now visible in DMS search!
        documentService.approveRevision(doc.externalId(), rev1.externalId(), "تأیید نهایی", admin.getId());
        documentService.publishRevision(doc.externalId(), rev1.externalId(), LocalDate.now(), false, admin.getId());
        assertThat(fileInfoRepository.search(codeKey, PageRequest.of(0, 10)).getContent()).isNotEmpty();
    }

    @Test
    @DisplayName("Multi-stage SEQUENTIAL workflow (Stage 1 ANY -> Stage 2 ALL) activates stages in order with zero duplicate notifications")
    void multiStageSequentialAnyThenAllAndZeroDuplicateNotifications() {
        appSettingService.createAndSelectImsRootFolder("IMS_STG_" + suffix, admin.getId());
        OrgUnitService.OrgUnitDTO mnt = orgUnitService.create("MNT" + suffix, "نت_" + suffix, null, admin.getId());

        ImsControlledDocumentService.ControlledDocumentDTO doc = documentService.createWithUpload(
                "WI", null, "دستورالعمل چندمرحله‌ای", mnt.id(),
                "multi-stage.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(sampleDocx("چندمرحله‌ای")),
                12, ImsConfidentiality.ORDINARY, admin.getId());
        ImsControlledDocumentService.RevisionDTO rev = documentService.listRevisions(doc.externalId(), admin.getId()).getFirst();

        // Author sends draft to IMS check first, then IMS manager launches multi-stage review
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "ارسال برای بررسی", admin.getId());
        // Stage 1: stage1A + stage1B (ANY: first approval completes Stage 1!)
        // Stage 2: stage2A + stage2B (ALL: both must approve before APPROVED!)
        documentService.submitRevisionForReview(doc.externalId(), rev.externalId(), "SEQUENTIAL", List.of(
                new ImsControlledDocumentService.ApproverSpec(stage1A.getId(), "سرپرست شیفت ۱", 1, "ANY"),
                new ImsControlledDocumentService.ApproverSpec(stage1B.getId(), "سرپرست شیفت ۲", 1, "ANY"),
                new ImsControlledDocumentService.ApproverSpec(stage2A.getId(), "مدیر فنی", 2, "ALL"),
                new ImsControlledDocumentService.ApproverSpec(stage2B.getId(), "مدیر تضمین کیفیت", 2, "ALL")
        ), admin.getId());

        // Stage 1 approvers are PENDING and each got EXACTLY ONE notification (no duplicate!)
        assertThat(documentService.listPendingApprovalsForUser(stage1A.getId())).hasSize(1);
        assertThat(documentService.listPendingApprovalsForUser(stage1B.getId())).hasSize(1);
        assertThat(notificationService.listForUser(stage1A.getId(), false, 20)).hasSize(1);
        assertThat(notificationService.listForUser(stage1B.getId(), false, 20)).hasSize(1);
        assertThat(workTaskService.countOpenInbox(stage1A.getId())).isEqualTo(1);

        // Stage 2 approvers are WAITING -> NOT in inbox, 0 notifications, 0 open tasks!
        assertThat(documentService.listPendingApprovalsForUser(stage2A.getId())).isEmpty();
        assertThat(documentService.listPendingApprovalsForUser(stage2B.getId())).isEmpty();
        assertThat(notificationService.listForUser(stage2A.getId(), false, 20)).isEmpty();
        assertThat(workTaskService.countOpenInbox(stage2A.getId())).isEqualTo(0);

        List<ImsControlledDocumentService.ApprovalStepDTO> steps =
                documentService.listRevisions(doc.externalId(), admin.getId()).getFirst().approvalSteps();
        String step1AExt = steps.stream().filter(s -> s.approverUserId() == stage1A.getId()).findFirst().orElseThrow().externalId();
        String step2AExt = steps.stream().filter(s -> s.approverUserId() == stage2A.getId()).findFirst().orElseThrow().externalId();
        String step2BExt = steps.stream().filter(s -> s.approverUserId() == stage2B.getId()).findFirst().orElseThrow().externalId();

        // Stage 1A approves -> Stage 1B automatically SKIPPED, Stage 2A & 2B activate from WAITING -> PENDING!
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), step1AExt, true, "تأیید مرحله ۱", stage1A.getId());

        List<ImsControlledDocumentService.ApprovalStepDTO> afterStage1 =
                documentService.listRevisions(doc.externalId(), admin.getId()).getFirst().approvalSteps();
        assertThat(afterStage1.stream().filter(s -> s.approverUserId() == stage1B.getId()).findFirst().orElseThrow().status())
                .isEqualTo("SKIPPED");
        assertThat(workTaskService.countOpenInbox(stage1A.getId())).isEqualTo(0);
        assertThat(workTaskService.countOpenInbox(stage1B.getId())).isEqualTo(0);

        assertThat(documentService.listPendingApprovalsForUser(stage2A.getId())).hasSize(1);
        assertThat(documentService.listPendingApprovalsForUser(stage2B.getId())).hasSize(1);
        assertThat(notificationService.listForUser(stage2A.getId(), false, 20)).hasSize(1);
        assertThat(workTaskService.countOpenInbox(stage2A.getId())).isEqualTo(1);

        // Stage 2 is ALL: Stage 2A approves -> still IN_REVIEW waiting for Stage 2B
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), step2AExt, true, "تأیید فنی", stage2A.getId());
        assertThat(documentService.listRevisions(doc.externalId(), admin.getId()).getFirst().status()).isEqualTo("IN_REVIEW");

        // Stage 2B approves -> revision auto-advances to APPROVED!
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), step2BExt, true, "تأیید کیفیت", stage2B.getId());
        assertThat(documentService.listRevisions(doc.externalId(), admin.getId()).getFirst().status()).isEqualTo("APPROVED");
        assertThat(workTaskService.countOpenInbox(stage2A.getId())).isEqualTo(0);
        assertThat(workTaskService.countOpenInbox(stage2B.getId())).isEqualTo(0);
    }

    @Test
    @DisplayName("Legacy pre-coded upload, Approved IMS Library, default USER unit-member access, personnel-code search, and direct audit evidence upload")
    void legacyUploadApprovedLibraryUnitMemberAccessAndAuditUpload() throws Exception {
        int imsRootId = appSettingService.createAndSelectImsRootFolder("IMS_LIB_" + suffix, admin.getId());
        OrgUnitService.OrgUnitDTO hr = orgUnitService.create("HR" + suffix, "منابع انسانی_" + suffix, null, admin.getId());
        OrgUnitService.OrgUnitDTO fin = orgUnitService.create("FIN" + suffix, "مالی_" + suffix, null, admin.getId());
        orgUnitService.assignUserToUnit(stage1A.getId(), hr.id(), admin.getId());
        orgUnitService.assignUserToUnit(otherUnitMember.getId(), fin.id(), admin.getId());

        // Pre-coded legacy document directly uploaded as EFFECTIVE
        String legacyCode = "PR-HR-OLD-" + suffix;
        ImsControlledDocumentService.ControlledDocumentDTO legacy = documentService.registerLegacyEffectiveDocument(
                "PR", legacyCode, "روش اجرایی ارزیابی عملکرد", hr.id(), "Rev-03",
                LocalDate.of(2025, 3, 21), 12, ImsConfidentiality.ORDINARY,
                "legacy-hr.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(sampleDocx("سند قدیمی")), admin.getId());
        assertThat(legacy.status()).isEqualTo("ACTIVE");
        assertThat(legacy.effectiveRevisionLabel()).isEqualTo("Rev-03");

        // Default USER role (FixedRole.USER_PERMISSIONS) member of HR sees it in /ims/approved-documents & can open and download!
        PermissionEnum[] userPerms = FixedRole.USER_PERMISSIONS.toArray(PermissionEnum[]::new);
        mockMvc.perform(get("/ims/approved-documents")
                        .with(user(principal(stage1A, userPerms)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(legacyCode)))
                .andExpect(content().string(containsString("id=\"nav-task-inbox\"")));

        mockMvc.perform(get("/ims/documents/{ext}", legacy.externalId())
                        .with(user(principal(stage1A, userPerms)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("روش اجرایی ارزیابی عملکرد")));

        mockMvc.perform(get("/ims/documents/{d}/revisions/{r}/download",
                        legacy.externalId(), legacy.effectiveRevisionExternalId())
                        .with(user(principal(stage1A, userPerms))))
                .andExpect(status().isOk());

        // Member of ANOTHER unit (FIN) gets 403 on HR's document
        mockMvc.perform(get("/ims/documents/{ext}", legacy.externalId())
                        .with(user(principal(otherUnitMember, userPerms)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isForbidden());

        // Personnel-code & full-name user search endpoint
        mockMvc.perform(get("/ims/users/search")
                        .param("q", String.valueOf(stage1A.getPersonelCode()))
                        .with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(stage1A.getId()))
                .andExpect(jsonPath("$[0].personelCode").value(String.valueOf(stage1A.getPersonelCode())));

        mockMvc.perform(get("/ims/users/search")
                        .param("q", "سلجوقی")
                        .with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(stage1A.getId()));

        // Direct audit evidence upload into {IMS_ROOT}/{Unit}/Audits
        ImsAuditService.ProgrammeDTO prog = auditService.createProgramme(
                1405, "INTERNAL", "ممیزی ۱۴۰۵", "کل واحدها", "انطباق",
                hr.id(), admin.getId(), null, null, ImsConfidentiality.ORDINARY, admin.getId());
        ImsAuditService.SessionDTO session = auditService.createSession(
                prog.externalId(), "جلسه منابع انسانی", hr.id(), admin.getId(), null, null, "خلاصه", admin.getId());
        ImsDocumentPort.StoredDocument evidence = auditService.uploadSessionEvidence(
                session.externalId(), "checklist.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(sampleDocx("شاهد ممیزی")), "EVIDENCE", null, "چک‌لیست تکمیل‌شده", admin.getId());
        assertThat(evidence.fileInfoId()).isPositive();
        Folder hrFolder = folderRepository.findByParentIdAndNameIgnoreCase(imsRootId, "منابع انسانی_" + suffix).orElseThrow();
        assertThat(folderRepository.findByParentIdAndNameIgnoreCase(hrFolder.getId(), "Audits")).isPresent();
    }

    @Test
    @DisplayName("User notification webhook preference persists and dispatches signed HTTP POST when notification is created")
    void userNotificationWebhookPreferenceAndDelivery() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> receivedBody = new AtomicReference<>();
        AtomicReference<String> receivedSig = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            receivedSig.set(exchange.getRequestHeaders().getFirst("X-Notification-Signature"));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            latch.countDown();
        });
        server.start();
        try {
            String hookUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";

            // Save via controller endpoint
            mockMvc.perform(post("/notifications/preferences")
                            .with(csrf())
                            .with(user(principal(stage1A, PermissionEnum.IMS_INBOX_PAGE)))
                            .param("webhookEnabled", "true")
                            .param("webhookUrl", hookUrl)
                            .param("webhookSecret", "top-secret-key"))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/notifications"));

            NotificationService.PreferenceDTO pref = notificationService.getPreference(stage1A.getId());
            assertThat(pref.webhookEnabled()).isTrue();
            assertThat(pref.webhookUrl()).isEqualTo(hookUrl);
            assertThat(pref.hasSecret()).isTrue();

            // Notify user -> in test transaction we verify direct dispatcher invocation cleanly
            var dto = notificationService.notifyUser(stage1A.getId(), NotificationKind.DOCUMENT_REVIEW_REQUESTED,
                    "درخواست تأیید آزمایشی", "متن اعلان", "CONTROLLED_DOCUMENT", 1, "/ims/inbox", null);
            assertThat(dto).isNotNull();

            // Also verify direct async delivery via dispatcher bean (since @Transactional test rolls back afterCommit)
            var stored = preferenceRepository.findByUserId(stage1A.getId()).orElseThrow();
            assertThat(stored.getWebhookSecret()).startsWith("v1:").doesNotContain("top-secret-key");
            notificationWebhookDispatcher.dispatchAsync(new com.hnp.filemanagement.notification.domain.NotificationWebhookDispatcher.Target(
                    stored.getId(), stage1A.getId(), hookUrl, stored.getWebhookSecret()), dto);
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(receivedBody.get()).contains("USER_NOTIFICATION").contains("DOCUMENT_REVIEW_REQUESTED");
            assertThat(receivedSig.get()).startsWith("sha256=");
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("A personal notification webhook reaches allowed hosts only - no address inside the network by a form anybody has")
    void personalWebhookHostMustBeAllowed() {
        for (String url : List.of("http://169.254.169.254/latest/meta-data", "http://10.0.0.5:9200/", "http://user@127.0.0.1/")) {
            assertThatThrownBy(() -> notificationService.savePreference(stage1A.getId(), true, url, null))
                    .isInstanceOf(InvalidDataException.class);
        }
        assertThat(notificationService.getPreference(stage1A.getId()).webhookEnabled()).isFalse();
    }

    private byte[] sampleDocx(String title) {
        return docxTemplateEngine.createSimpleRtlDocx(title, "محتوای آزمایشی", Map.of("نوع", "آزمایشی"), null, null);
    }

    private User saveUser(String username, String firstName, String lastName, int personelCode, Role role) {
        User u = TestData.user();
        u.setUsername(username);
        u.setFirstName(firstName);
        u.setLastName(lastName);
        u.setPersonelCode(personelCode);
        u.setEnabled(1);
        u.setState(0);
        if (role != null) {
            u.getRoles().add(role);
        }
        return userRepository.save(u);
    }

    private static UserDetailsImpl principal(User user, PermissionEnum... permissions) {
        UserDetailsImpl details = new UserDetailsImpl();
        details.setId(user.getId());
        details.setUsername(user.getUsername());
        details.setPassword("irrelevant");
        details.setEnabled(1);
        details.setState(0);
        details.setLoginType(0);
        details.setPermissions(List.of(permissions));
        return details;
    }
}

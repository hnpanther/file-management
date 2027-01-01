package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocument;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlNumberingService;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlScopeService;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.notification.domain.NotificationDTO;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.trash.TrashEntry;
import com.hnp.filemanagement.trash.TrashEntryRepository;
import com.hnp.filemanagement.trash.TrashPurge;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration tests for IMS Core Foundation (8.14, 8.15), Notifications (13.3), the
 * redaction of files, and the Recycle-Bin Purge Guard (DMS-INT-07).
 */
@SpringBootTest
@Transactional
@TestPropertySource(properties = "filemanagement.folder-access.enabled=true")
class DocControlFoundationAndSecurityTest extends DatabaseSupport {

    @Autowired private OrgUnitService orgUnitService;
    @Autowired private DocControlScopeService scopeService;
    @Autowired private DocControlNumberingService numberingService;
    @Autowired private com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort documentPort;
    @Autowired private com.hnp.filemanagement.doccontrol.document.persistence.ControlledDocumentRepository documents;
    @Autowired private NotificationService notificationService;
    @Autowired private FileService fileService;
    @Autowired private TrashPurge trashPurge;
    @Autowired private TrashEntryRepository trashEntryRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private FolderRepository folderRepository;
    @Autowired private TagGroupRepository tagGroupRepository;

    private User admin;
    private User regularUser;
    private Role imsRole;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));
        admin = TestData.user();
        admin.setUsername("imsadmin" + TestData.nextSequence());
        admin.getRoles().add(adminRole);
        admin = userRepository.save(admin);

        imsRole = roleRepository.save(TestData.role("IMS_AUDITOR_" + TestData.nextSequence()));
        regularUser = TestData.user();
        regularUser.setUsername("imsuser" + TestData.nextSequence());
        regularUser.getRoles().add(imsRole);
        regularUser = userRepository.save(regularUser);
    }

    @Test
    @DisplayName("org unit materialized paths, unit-scoped role grants, and confidentiality tiers enforce strict access")
    void unitScopeAndConfidentiality() {
        OrgUnitService.OrgUnitDTO ops = orgUnitService.create("OPS" + TestData.nextSequence(), "عملیات", null, admin.getId());
        OrgUnitService.OrgUnitDTO qa = orgUnitService.create("QA" + TestData.nextSequence(), "تضمین کیفیت", ops.id(), admin.getId());
        OrgUnitService.OrgUnitDTO hr = orgUnitService.create("HR" + TestData.nextSequence(), "منابع انسانی", null, admin.getId());

        assertThat(qa.path()).isEqualTo(ops.path() + qa.id() + "/");
        assertThat(qa.depth()).isEqualTo(1);

        // Before grant: regular user cannot read ops/qa/hr
        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), Confidentiality.ORDINARY, false)).isFalse();

        // Grant READ on OPS including below -> covers OPS and QA, NOT HR
        orgUnitService.addGrant(imsRole.getId(), ops.id(), true, "READ", admin.getId());
        assertThat(scopeService.canRead(regularUser.getId(), ops.id(), Confidentiality.ORDINARY, false)).isTrue();
        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), Confidentiality.ORDINARY, false)).isTrue();
        assertThat(scopeService.canRead(regularUser.getId(), hr.id(), Confidentiality.ORDINARY, false)).isFalse();
        assertThat(scopeService.canWrite(regularUser.getId(), qa.id(), Confidentiality.ORDINARY, false)).isFalse();

        // Confidential record still denied without DOC_CONTROL_READ_CONFIDENTIAL even when unit is granted
        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), Confidentiality.CONFIDENTIAL, true)).isFalse();

        Permission confPerm = permissionRepository.findByPermissionName(PermissionEnum.DOC_CONTROL_READ_CONFIDENTIAL)
                .orElseGet(() -> permissionRepository.save(TestData.permission(PermissionEnum.DOC_CONTROL_READ_CONFIDENTIAL)));
        imsRole.getPermissions().add(confPerm);
        roleRepository.saveAndFlush(imsRole);

        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), Confidentiality.CONFIDENTIAL, false)).isTrue();
        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), Confidentiality.HIGHLY_CONFIDENTIAL, false)).isFalse();
    }

    @Test
    @DisplayName("numbers are given one after the other within their scope")
    void numbering() {
        String scope = "TST" + TestData.nextSequence();
        assertThat(numberingService.nextCode("PR", scope)).isEqualTo("PR-" + scope + "-001");
        assertThat(numberingService.nextCode("PR", scope)).isEqualTo("PR-" + scope + "-002");
    }

    @Test
    @DisplayName("a file is named to who may read it only, and one a controlled document holds is never purged")
    void fileRedactionAndPurgeGuard() {
        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, admin).subCategory();
        Folder secretFolder = FolderFixture.tag(folderRepository, sub, admin, "secret" + TestData.nextSequence());

        FileInfoDTO upload = new FileInfoDTO();
        upload.setFolderId(secretFolder.getId());
        upload.setDescription("audit evidence");
        upload.setMultipartFile(new MockMultipartFile("multipartFile", "evidence-secret.txt", "text/plain",
                "confidential evidence".getBytes(StandardCharsets.UTF_8)));
        FileDetailsDTO stored = fileService.createNewFile(upload, admin.getId(), FileService.PRIVATE);

        ControlledDocument document = new ControlledDocument();
        document.setExternalId(UUID.randomUUID().toString());
        document.setCode("PR-GUARD-" + TestData.nextSequence());
        document.setTitle("سند محرمانه");
        document.setDocumentType("PR");
        document.setStatus("DRAFT");
        document.setFileInfoId(stored.getFileInfoId());
        document.setCreatedByUserId(admin.getId());
        document.setCreatedAt(Instant.now());
        documents.saveAndFlush(document);

        var forAdmin = documentPort.resolveForViewer(stored.getFileInfoId(), stored.getId(), admin.getId());
        assertThat(forAdmin.accessible()).isTrue();
        assertThat(forAdmin.fileName()).isEqualTo("evidence-secret.txt");

        var forOther = documentPort.resolveForViewer(stored.getFileInfoId(), stored.getId(), regularUser.getId());
        assertThat(forOther.accessible()).isFalse();
        assertThat(forOther.fileName()).isNull();
        assertThat(forOther.folderPath()).isNull();

        // Moving the file into the recycle bin is still allowed, but permanent purge MUST be blocked by DocControlTrashPurgeGuard!
        fileService.deleteCompleteFileById(stored.getFileInfoId(), admin.getId());
        List<TrashEntry> binEntries = trashEntryRepository.findAll();
        TrashEntry entry = binEntries.stream()
                .filter(e -> stored.getFileInfoId().equals(e.getFileInfoId()))
                .findFirst().orElseThrow();

        assertThatThrownBy(() -> trashPurge.purge(entry.getId(), admin.getId()))
                .isInstanceOf(DependencyResourceException.class)
                .hasMessageContaining("controlled document");
    }

    @Test
    @DisplayName("notifications deduplicate by dedupeKey and track unread counts cleanly")
    void notificationsLifecycle() {
        String key = "dedupe-" + TestData.nextSequence();
        NotificationDTO first = notificationService.notifyUser(regularUser.getId(), NotificationKind.TASK_ASSIGNED,
                "وظیفه جدید", "شرح", "CAPA_CASE", 1, "/document-control/inbox", key);
        NotificationDTO duplicate = notificationService.notifyUser(regularUser.getId(), NotificationKind.TASK_ASSIGNED,
                "وظیفه تکراری", "شرح", "CAPA_CASE", 1, "/document-control/inbox", key);

        assertThat(first).isNotNull();
        assertThat(duplicate).isNull();
        assertThat(notificationService.unreadCount(regularUser.getId())).isEqualTo(1);

        notificationService.markRead(first.externalId(), regularUser.getId());
        assertThat(notificationService.unreadCount(regularUser.getId())).isZero();
    }
}

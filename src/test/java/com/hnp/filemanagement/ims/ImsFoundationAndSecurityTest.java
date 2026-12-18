package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.ims.core.domain.ImsCalendarService;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsDocumentLinkService;
import com.hnp.filemanagement.ims.core.domain.ImsNumberingService;
import com.hnp.filemanagement.ims.core.domain.ImsScopeService;
import com.hnp.filemanagement.ims.core.domain.ImsStandardService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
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
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Integration tests for IMS Core Foundation (8.14, 8.15), Notifications (13.3), DOC-LINK access
 * redaction, and the Recycle-Bin Purge Guard (DMS-INT-07).
 */
@SpringBootTest
@Transactional
@TestPropertySource(properties = "filemanagement.folder-access.enabled=true")
class ImsFoundationAndSecurityTest extends DatabaseSupport {

    @Autowired private OrgUnitService orgUnitService;
    @Autowired private ImsScopeService scopeService;
    @Autowired private ImsStandardService standardService;
    @Autowired private ImsCalendarService calendarService;
    @Autowired private ImsNumberingService numberingService;
    @Autowired private ImsDocumentLinkService linkService;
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
        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), ImsConfidentiality.ORDINARY, false)).isFalse();

        // Grant READ on OPS including below -> covers OPS and QA, NOT HR
        orgUnitService.addGrant(imsRole.getId(), ops.id(), true, "READ", admin.getId());
        assertThat(scopeService.canRead(regularUser.getId(), ops.id(), ImsConfidentiality.ORDINARY, false)).isTrue();
        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), ImsConfidentiality.ORDINARY, false)).isTrue();
        assertThat(scopeService.canRead(regularUser.getId(), hr.id(), ImsConfidentiality.ORDINARY, false)).isFalse();
        assertThat(scopeService.canWrite(regularUser.getId(), qa.id(), ImsConfidentiality.ORDINARY, false)).isFalse();

        // Confidential record still denied without IMS_READ_CONFIDENTIAL even when unit is granted
        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), ImsConfidentiality.CONFIDENTIAL, true)).isFalse();

        Permission confPerm = permissionRepository.findByPermissionName(PermissionEnum.IMS_READ_CONFIDENTIAL)
                .orElseGet(() -> permissionRepository.save(TestData.permission(PermissionEnum.IMS_READ_CONFIDENTIAL)));
        imsRole.getPermissions().add(confPerm);
        roleRepository.saveAndFlush(imsRole);

        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), ImsConfidentiality.CONFIDENTIAL, false)).isTrue();
        assertThat(scopeService.canRead(regularUser.getId(), qa.id(), ImsConfidentiality.HIGHLY_CONFIDENTIAL, false)).isFalse();
    }

    @Test
    @DisplayName("standards/editions/clauses, Jalali work calendar skipping Fridays and holidays, and atomic numbering")
    void standardsCalendarAndNumbering() {
        var std = standardService.createStandard("ISO9001_" + TestData.nextSequence(), "مدیریت کیفیت", null, admin.getId());
        var ed = standardService.createEdition(std.id(), "2015", "ویرایش ۲۰۱۵", admin.getId());
        var clause = standardService.createClause(ed.id(), "7.5", "اطلاعات مدون", null, admin.getId());
        assertThat(standardService.listClauses(ed.id())).extracting(ImsStandardService.ClauseDTO::code).contains("7.5");
        assertThat(clause.editionId()).isEqualTo(ed.id());

        // Find next Thursday, add a Saturday holiday -> 2 working days after Thursday skips Fri + Sat -> Monday!
        LocalDate thursday = LocalDate.of(2026, 12, 17);
        assertThat(thursday.getDayOfWeek()).isEqualTo(DayOfWeek.THURSDAY);
        LocalDate saturday = thursday.plusDays(2);
        calendarService.addHoliday(saturday, "تعطیل آزمایشی", admin.getId());
        assertThat(calendarService.addWorkingDays(thursday, 2)).isEqualTo(thursday.plusDays(4)); // Sun (1) + Mon (2)

        String scope = "TST" + TestData.nextSequence();
        assertThat(numberingService.nextCode("AUD", scope)).isEqualTo("AUD-" + scope + "-001");
        assertThat(numberingService.nextCode("AUD", scope)).isEqualTo("AUD-" + scope + "-002");
    }

    @Test
    @DisplayName("DOC-LINK redacts restricted files from unauthorized viewers and TrashPurgeGuard blocks permanent purge of evidence")
    void documentLinkRedactionAndPurgeGuard() {
        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, admin).subCategory();
        Folder secretFolder = FolderFixture.tag(folderRepository, sub, admin, "secret" + TestData.nextSequence());

        FileInfoDTO upload = new FileInfoDTO();
        upload.setFolderId(secretFolder.getId());
        upload.setDescription("audit evidence");
        upload.setMultipartFile(new MockMultipartFile("multipartFile", "evidence-secret.txt", "text/plain",
                "confidential evidence".getBytes(StandardCharsets.UTF_8)));
        FileDetailsDTO stored = fileService.createNewFile(upload, admin.getId(), FileService.PRIVATE);

        linkService.linkDocument("FINDING", 999, stored.getFileInfoId(), stored.getId(),
                "EVIDENCE", null, "شاهد ممیزی", admin.getId());

        // Admin sees full filename & link; regularUser (without folder grant) sees redacted DocumentRef!
        var adminLinks = linkService.listForSubject("FINDING", 999, admin.getId());
        assertThat(adminLinks).hasSize(1);
        assertThat(adminLinks.get(0).document().accessible()).isTrue();
        assertThat(adminLinks.get(0).document().fileName()).isEqualTo("evidence-secret.txt");

        var userLinks = linkService.listForSubject("FINDING", 999, regularUser.getId());
        assertThat(userLinks).hasSize(1);
        assertThat(userLinks.get(0).document().accessible()).isFalse();
        assertThat(userLinks.get(0).document().fileName()).isNull();
        assertThat(userLinks.get(0).document().folderPath()).isNull();

        // Moving the file into the recycle bin is still allowed, but permanent purge MUST be blocked by ImsTrashPurgeGuard!
        fileService.deleteCompleteFileById(stored.getFileInfoId(), admin.getId());
        List<TrashEntry> binEntries = trashEntryRepository.findAll();
        TrashEntry entry = binEntries.stream()
                .filter(e -> stored.getFileInfoId().equals(e.getFileInfoId()))
                .findFirst().orElseThrow();

        assertThatThrownBy(() -> trashPurge.purge(entry.getId(), admin.getId()))
                .isInstanceOf(DependencyResourceException.class)
                .hasMessageContaining("IMS");
    }

    @Test
    @DisplayName("notifications deduplicate by dedupeKey and track unread counts cleanly")
    void notificationsLifecycle() {
        String key = "dedupe-" + TestData.nextSequence();
        NotificationDTO first = notificationService.notifyUser(regularUser.getId(), NotificationKind.TASK_ASSIGNED,
                "وظیفه جدید", "شرح", "CAPA_CASE", 1, "/ims/inbox", key);
        NotificationDTO duplicate = notificationService.notifyUser(regularUser.getId(), NotificationKind.TASK_ASSIGNED,
                "وظیفه تکراری", "شرح", "CAPA_CASE", 1, "/ims/inbox", key);

        assertThat(first).isNotNull();
        assertThat(duplicate).isNull();
        assertThat(notificationService.unreadCount(regularUser.getId())).isEqualTo(1);

        notificationService.markRead(first.externalId(), regularUser.getId());
        assertThat(notificationService.unreadCount(regularUser.getId())).isZero();
    }
}

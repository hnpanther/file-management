package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateEngine;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateService;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import jakarta.persistence.EntityManager;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What a controlled document's life leaves behind when it ends, is decided for somebody else, or is only read by the
 * application.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DocControlScopeAndLifecycleTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private ControlledDocumentService documents;
    @Autowired private WordTemplateService templates;
    @Autowired private DocxTemplateEngine docx;
    @Autowired private OrgUnitService units;
    @Autowired private WorkTaskService tasks;
    @Autowired private com.hnp.filemanagement.notification.domain.NotificationService notifications;
    @Autowired private AppSettingService settings;
    @Autowired private com.hnp.filemanagement.folder.domain.FolderService folderService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private EntityManager entityManager;
    @Autowired private JdbcTemplate jdbc;

    private User admin;
    private User insider;
    private User outsider;
    private OrgUnitService.OrgUnitDTO unit;

    @BeforeEach
    void setUp() {
        int seq = TestData.nextSequence();
        Role adminRole = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> roleRepository.save(TestData.role(FixedRole.ADMIN.roleName())));
        admin = person(adminRole, null);
        settings.createAndSelectDocControlRootFolder("IMS_SCOPE_" + seq, admin.getId());
        unit = units.create("SCA" + seq, "واحد الف " + seq, null, admin.getId());
        var other = units.create("SCB" + seq, "واحد ب " + seq, null, admin.getId());

        // The two hold the same permissions and differ in their unit alone.
        Set<PermissionEnum> permissions = EnumSet.of(PermissionEnum.DOC_CONTROL_DOCUMENT_PAGE, PermissionEnum.DOC_CONTROL_SUBMIT_DRAFT);
        Role insideRole = role("SCOPE_IN_" + seq, permissions);
        Role outsideRole = role("SCOPE_OUT_" + seq, permissions);
        insider = person(insideRole, unit.id());
        outsider = person(outsideRole, other.id());
        units.addGrant(insideRole.getId(), unit.id(), false, "WRITE", admin.getId());
        units.addGrant(outsideRole.getId(), other.id(), false, "WRITE", admin.getId());
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("An obsolete document leaves nothing on its way: no open step, no task, and no draft that could revive it")
    void obsoleteEndsWhatWasOnItsWay() {
        var doc = published("سند منسوخ");
        documents.addRevision(doc.externalId(), null, "بازنگری", admin.getId());
        var draft = documents.listRevisions(doc.externalId(), admin.getId()).getFirst();
        documents.sendDraftToImsCheck(doc.externalId(), draft.externalId(), null, admin.getId());
        documents.submitRevisionForReview(doc.externalId(), draft.externalId(), "SEQUENTIAL",
                List.of(new ControlledDocumentService.ApproverSpec(insider.getId(), "بازبین")), admin.getId());
        assertThat(documents.listPendingApprovalsForUser(insider.getId())).hasSize(1);

        documents.markObsolete(doc.externalId(), "جایگزین شد", admin.getId());
        entityManager.flush();

        assertThat(documents.listRevisions(doc.externalId(), admin.getId()))
                .extracting(ControlledDocumentService.RevisionDTO::status).containsOnly("OBSOLETE");
        assertThat(documents.listPendingApprovalsForUser(insider.getId())).isEmpty();
        assertThat(tasks.countOpenInbox(insider.getId())).isZero();
        assertThat(tasks.listForSubject(ControlledDocumentService.SUBJECT_TYPE, doc.id())).allMatch(t -> t.status().isTerminal());
        assertThatThrownBy(() -> documents.publishRevision(doc.externalId(), draft.externalId(), null, admin.getId()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("The signed copy names who decided, and reading a file to sign it is nobody's download")
    void signedByWhoDecided() throws Exception {
        var doc = documents.createWithUpload("WI", null, "دستورالعمل", unit.id(), "d.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                DocControlContent.of(sampleDocx()), 12, Confidentiality.ORDINARY, admin.getId());
        var rev = documents.listRevisions(doc.externalId(), admin.getId()).getFirst();
        documents.sendDraftToImsCheck(doc.externalId(), rev.externalId(), null, admin.getId());
        documents.submitRevisionForReview(doc.externalId(), rev.externalId(), "SEQUENTIAL",
                List.of(new ControlledDocumentService.ApproverSpec(insider.getId(), "بازبین")), admin.getId());
        var step = documents.listPendingApprovalsForUser(insider.getId()).getFirst();
        documents.decideApprovalStep(doc.externalId(), rev.externalId(), step.stepExternalId(), true, null, admin.getId());

        long before = downloads();
        documents.generateSignedDocx(doc.externalId(), rev.externalId(), admin.getId());
        // The recorder writes off the request: give a wrong one the time to show.
        Thread.sleep(1500);
        assertThat(downloads()).isEqualTo(before);

        byte[] signed = documents.downloadRevision(doc.externalId(), rev.externalId(), true, admin.getId()).content().getContentAsByteArray();
        try (XWPFDocument word = new XWPFDocument(new ByteArrayInputStream(signed))) {
            String table = word.getTables().getLast().getText();
            assertThat(table).contains(admin.getUsername()).doesNotContain(insider.getUsername());
        }
    }

    @Test
    @DisplayName("The title of a document in force is not its next draft's author's to change")
    void titleInForce() {
        var doc = published("عنوان نافذ");
        // Handed to an author who holds no coordinating permission.
        documents.addRevision(doc.externalId(), null, "بازنگری", admin.getId());
        var draft = documents.listRevisions(doc.externalId(), admin.getId()).getFirst();
        jdbc.update("UPDATE controlled_document_revision SET created_by_user_id = ? WHERE id = ?", insider.getId(), draft.id());
        entityManager.clear();
        assertThatThrownBy(() -> documents.updateDraftRevisionWithUpload(doc.externalId(), draft.externalId(), "عنوان دیگر",
                null, null, null, "شرح", insider.getId())).isInstanceOf(InvalidDataException.class);
        documents.updateDraftRevisionWithUpload(doc.externalId(), draft.externalId(), doc.title(),
                null, null, null, "شرح تازه", insider.getId());
        assertThat(documents.getByExternalId(doc.externalId(), admin.getId()).title()).isEqualTo("عنوان نافذ");
    }

    @Test
    @DisplayName("A form's table takes the template's columns only, each checked as its own field, and no endless rows")
    void repeatingGroupIsChecked() {
        String schema = """
                {"fields": [{"key": "items", "label": "اقلام", "type": "repeating_group", "required": true, "columns": [
                  {"key": "name", "label": "نام", "type": "text", "required": true},
                  {"key": "count", "label": "تعداد", "type": "number", "required": false}]}]}
                """;
        int workFolderId = folderService.create(folderService.root().getId(), "WT_SCOPE_" + TestData.nextSequence(),
                "کاری", null, "WT_SCOPE", admin.getId()).id();
        var template = templates.createTemplate("SCOPE_" + TestData.nextSequence(), "فرم", null, "FR", workFolderId, unit.id(),
                schema, admin.getId());
        var version = templates.listVersions(template.externalId(), admin.getId()).getFirst();
        templates.publishVersion(version.externalId(), admin.getId());
        refused(() -> templates.generateStarterDocx(version.externalId(), outsider.getId()));

        for (List<Map<String, String>> rows : List.<List<Map<String, String>>>of(
                List.of(Map.of("name", "", "count", "3")),
                List.of(Map.of("name", "پیچ", "count", "سه")),
                List.of(Map.of("name", " ", "injected", "x")),
                Collections.nCopies(501, Map.of("name", "پیچ")))) {
            assertThatThrownBy(() -> submit(template, rows)).isInstanceOf(InvalidDataException.class);
        }
        submit(template, List.of(Map.of("name", "پیچ", "count", "3", "injected", "ساختگی"), Map.of()));
        entityManager.flush();
        String stored = jdbc.queryForObject("SELECT data_json::text FROM word_template_submission ORDER BY id DESC LIMIT 1", String.class);
        assertThat(stored).contains("پیچ").doesNotContain("injected").doesNotContain("ساختگی");
    }

    @Test
    @DisplayName("A signature image is shown to its owner and the administrator, not to whoever may open the documents")
    void signatureIsItsOwners() throws Exception {
        String path = "/document-control/signatures/" + insider.getId() + "/image";
        mockMvc.perform(get(path).with(user(principal(outsider, PermissionEnum.DOC_CONTROL_DOCUMENT_PAGE))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(path).with(user(principal(insider, PermissionEnum.DOC_CONTROL_DOCUMENT_PAGE))))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(path).with(user(principal(admin, PermissionEnum.ADMIN)))).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------

    private static void refused(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(AccessDeniedException.class);
    }

    private long unread(int userId, String kind) {
        return notifications.listForUser(userId, true, 100).stream().filter(n -> n.kind().toString().equals(kind)).count();
    }

    private void submit(WordTemplateService.TemplateDTO template, List<Map<String, String>> rows) {
        templates.submitForm(template.externalId(), "ثبت", Map.of(), Map.of("items", rows), null, null, admin.getId());
    }

    private ControlledDocumentService.ControlledDocumentDTO published(String title) {
        var doc = documents.createWithUpload("WI", null, title, unit.id(), "d.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                DocControlContent.of(sampleDocx()), 12, Confidentiality.ORDINARY, admin.getId());
        var rev = documents.listRevisions(doc.externalId(), admin.getId()).getFirst();
        documents.approveRevision(doc.externalId(), rev.externalId(), null, admin.getId());
        documents.publishRevision(doc.externalId(), rev.externalId(), null, admin.getId());
        return doc;
    }

    private byte[] sampleDocx() {
        return docx.createSimpleRtlDocx("عنوان", "متن", Map.of("نوع", "آزمایشی"), null, null);
    }

    private long downloads() {
        return jdbc.queryForObject("SELECT count(*) FROM file_download WHERE user_id = " + admin.getId(), Long.class);
    }

    private User person(Role role, Integer unitId) {
        User person = TestData.user();
        person.setRoles(new HashSet<>(Set.of(role)));
        person.setOrgUnitId(unitId);
        return userRepository.saveAndFlush(person);
    }

    private Role role(String name, Set<PermissionEnum> permissions) {
        Role role = new Role();
        role.setRoleName(name);
        Set<Permission> held = new HashSet<>();
        for (PermissionEnum permission : permissions) {
            held.add(permissionRepository.findByPermissionName(permission).orElseGet(() -> {
                Permission created = new Permission();
                created.setPermissionName(permission);
                return permissionRepository.save(created);
            }));
        }
        role.setPermissions(held);
        return roleRepository.save(role);
    }

    private static UserDetailsImpl principal(User person, PermissionEnum... permissions) {
        UserDetailsImpl details = new UserDetailsImpl();
        details.setId(person.getId());
        details.setUsername(person.getUsername());
        details.setPassword("irrelevant");
        details.setEnabled(1);
        details.setState(0);
        details.setLoginType(0);
        details.setPermissions(List.of(permissions));
        return details;
    }
}

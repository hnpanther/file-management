package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.ims.port.ImsContent;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.domain.DocxTemplateEngine;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.document.domain.ImsFormTemplateService;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskPriority;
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
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Holding an IMS permission is not holding every unit's records: each audit, CAPA and task operation asks for the
 * record's unit and confidentiality as well. And what a controlled document's life leaves behind when it ends, is
 * decided for somebody else, or is only read by the application.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ImsScopeAndLifecycleTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private ImsAuditService audits;
    @Autowired private ImsCapaService capa;
    @Autowired private ImsControlledDocumentService documents;
    @Autowired private ImsFormTemplateService templates;
    @Autowired private DocxTemplateEngine docx;
    @Autowired private OrgUnitService units;
    @Autowired private WorkTaskService tasks;
    @Autowired private com.hnp.filemanagement.notification.domain.NotificationService notifications;
    @Autowired private AppSettingService settings;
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
        settings.createAndSelectImsRootFolder("IMS_SCOPE_" + seq, admin.getId());
        unit = units.create("SCA" + seq, "واحد الف " + seq, null, admin.getId());
        var other = units.create("SCB" + seq, "واحد ب " + seq, null, admin.getId());

        // The two hold the same permissions and differ in their unit alone.
        Set<PermissionEnum> permissions = EnumSet.of(PermissionEnum.IMS_AUDIT_PAGE, PermissionEnum.IMS_AUDIT_MANAGE,
                PermissionEnum.IMS_CAPA_PAGE, PermissionEnum.IMS_CAPA_MANAGE, PermissionEnum.IMS_CAPA_VERIFY,
                PermissionEnum.IMS_TASK_ACTION, PermissionEnum.IMS_DOCUMENT_PAGE, PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT);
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
    @DisplayName("Another unit's audit can be neither read nor changed by its id, and approving takes the approval permission")
    void auditsAreKeptToTheirUnit() {
        var programme = audits.createProgramme(1405, "INTERNAL", "ممیزی", null, null, unit.id(), insider.getId(),
                null, null, ImsConfidentiality.ORDINARY, insider.getId());
        audits.transitionProgramme(programme.externalId(), "SUBMITTED", null, insider.getId());
        assertThatThrownBy(() -> audits.transitionProgramme(programme.externalId(), "APPROVED", null, insider.getId()))
                .isInstanceOf(AccessDeniedException.class);
        audits.transitionProgramme(programme.externalId(), "APPROVED", null, admin.getId());
        var session = audits.createSession(programme.externalId(), "جلسه", unit.id(), insider.getId(), null,
                LocalDate.of(2026, 12, 22), null, insider.getId());
        var finding = audits.createFinding(session.externalId(), "MAJ", null, "یافته", "شرح", null, null,
                ImsConfidentiality.ORDINARY, insider.getId());

        int stranger = outsider.getId();
        refused(() -> audits.getProgramme(programme.externalId(), stranger));
        refused(() -> audits.listSessions(programme.externalId(), stranger));
        refused(() -> audits.transitionProgramme(programme.externalId(), "IN_PROGRESS", null, stranger));
        refused(() -> audits.createSession(programme.externalId(), "x", unit.id(), stranger, null, null, null, stranger));
        refused(() -> audits.getSession(session.externalId(), stranger));
        refused(() -> audits.transitionSession(session.externalId(), "IN_PROGRESS", null, stranger));
        refused(() -> audits.listReportRevisions(session.externalId(), stranger));
        refused(() -> audits.getFinding(finding.externalId(), stranger));
        refused(() -> audits.createFinding(session.externalId(), "MIN", null, "x", "y", null, null,
                ImsConfidentiality.ORDINARY, stranger));
        refused(() -> audits.submitFinding(finding.externalId(), stranger));
        refused(() -> audits.reviewFinding(finding.externalId(), true, null, stranger));
        refused(() -> capa.createFromFinding(finding.externalId(), null, null, stranger));
        assertThat(audits.listProgrammes(stranger, null)).extracting(ImsAuditService.ProgrammeDTO::id).doesNotContain(programme.id());
        assertThat(audits.listProgrammes(insider.getId(), null)).filteredOn(p -> p.id() == programme.id()).hasSize(1);
    }

    @Test
    @DisplayName("Another unit's CAPA is closed to every operation, and effectiveness cannot skip the work")
    void casesAreKeptToTheirUnit() {
        var kase = capa.createManual("NONCONFORMITY", "MAJ", "HIGH", "عدم انطباق", "شرح مشکل", null, unit.id(),
                insider.getId(), null, null, false, ImsConfidentiality.ORDINARY, insider.getId());
        int stranger = outsider.getId();
        refused(() -> capa.getByExternalId(kase.externalId(), stranger));
        refused(() -> capa.listRootCauses(kase.externalId(), stranger));
        refused(() -> capa.listAssessments(kase.externalId(), stranger));
        refused(() -> capa.transition(kase.externalId(), "IN_PROGRESS", null, stranger));
        refused(() -> capa.addRootCause(kase.externalId(), "5WHY", "چرا", stranger));
        refused(() -> capa.addActionTask(kase.externalId(), "کار", null, stranger, null, WorkTaskPriority.LOW, null, stranger));
        refused(() -> capa.recordEffectiveness(kase.externalId(), "EFFECTIVE", 90, null, null, stranger));
        refused(() -> capa.requireWriteAccess(kase.externalId(), stranger));
        assertThat(capa.listVisible(stranger, ImsCapaService.Filter.NONE)).extracting(ImsCapaService.ActionCaseDTO::id).doesNotContain(kase.id());

        assertThatThrownBy(() -> capa.recordEffectiveness(kase.externalId(), "EFFECTIVE", 90, null, null, insider.getId()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("A deadline is moved by who oversees the task, asked for by who does it, and nobody else touches it")
    void taskOperationsAskWhoYouAre() throws Exception {
        var kase = capa.createManual("NONCONFORMITY", "MIN", "LOW", "عدم انطباق", "شرح", null, unit.id(),
                admin.getId(), null, null, false, ImsConfidentiality.ORDINARY, admin.getId());
        Instant due = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        WorkTaskDTO task = capa.addActionTask(kase.externalId(), "اقدام", null, insider.getId(), null,
                WorkTaskPriority.MEDIUM, due, admin.getId());

        refused(() -> tasks.requestExtension(task.externalId(), due.plus(9, ChronoUnit.DAYS), "x", false, List.of(), outsider.getId()));
        mockMvc.perform(extend(task, outsider)).andExpect(status().isForbidden());
        assertThat(tasks.getByExternalId(task.externalId()).currentDueAt()).isEqualTo(due);

        // The one it binds holds the verifying permission too, and still only asks.
        mockMvc.perform(extend(task, insider)).andExpect(status().is3xxRedirection());
        assertThat(tasks.getByExternalId(task.externalId()).currentDueAt()).isEqualTo(due);
        assertThat(tasks.extensionsOf(task.id())).singleElement().extracting("status").isEqualTo("PENDING");
        mockMvc.perform(extend(task, admin)).andExpect(status().is3xxRedirection());
        assertThat(tasks.getByExternalId(task.externalId()).currentDueAt()).isAfter(due);

        // Nobody was named to verify it: a verifier of another unit is not one of this.
        tasks.submitTask(task.externalId(), "انجام شد", null, insider.getId(), false);
        mockMvc.perform(post("/ims/tasks/{id}/verify", task.externalId()).param("approved", "true").with(csrf())
                .with(user(principal(outsider, PermissionEnum.IMS_CAPA_VERIFY))));
        assertThat(tasks.getByExternalId(task.externalId()).status().isTerminal()).isFalse();
    }

    @Test
    @DisplayName("Who oversees a task finds the request to extend it, answers it once, and whoever asked is told")
    void extensionRequestsAreAnswered() throws Exception {
        Instant due = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        WorkTaskDTO task = action("اقدام قابل تمدید", outsider.getId(), due);
        int asker = insider.getId();
        int verifier = outsider.getId();
        mockMvc.perform(extend(task, insider)).andExpect(status().is3xxRedirection());
        int request = tasks.extensionsOf(task.id()).getFirst().getId();

        // The verifier sees it with its buttons, the asker that it waits, and neither they nor another unit may answer it.
        String decide = "/ims/tasks/" + task.externalId() + "/extensions/" + request + "/decide";
        assertThat(inbox(outsider)).contains(decide);
        assertThat(inbox(insider)).doesNotContain(decide).contains("در انتظار تصمیم است");
        assertThat(unread(verifier, "TASK_EXTENSION_REQUESTED")).isEqualTo(1);
        mockMvc.perform(decide(task, request, true, null, insider)).andExpect(status().isForbidden());
        refused(() -> tasks.decideExtension(task.externalId(), request, true, null, asker));
        mockMvc.perform(get("/ims/capa/{id}", caseOf(task)).with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk()).andExpect(content().string(containsString(decide)));

        // A refusal says why.
        mockMvc.perform(decide(task, request, false, " ", outsider)).andExpect(flash().attributeExists("imsError"));
        mockMvc.perform(decide(task, request, false, "منابع کافی است", outsider)).andExpect(flash().attributeExists("imsSuccess"));
        assertThat(tasks.getByExternalId(task.externalId()).currentDueAt()).isEqualTo(due);
        assertThat(tasks.extensionsOf(task.id())).singleElement().satisfies(e -> {
            assertThat(e.getStatus()).isEqualTo("REJECTED");
            assertThat(e.getDecidedByUserId()).isEqualTo(verifier);
            assertThat(e.getDecisionNote()).isEqualTo("منابع کافی است");
        });
        assertThat(unread(verifier, "TASK_EXTENSION_REQUESTED")).isZero();
        assertThat(unread(asker, "TASK_EXTENSION_DECIDED")).isEqualTo(1);
        mockMvc.perform(decide(task, request, true, null, outsider)).andExpect(flash().attributeExists("imsError"));
        assertThat(tasks.getByExternalId(task.externalId()).currentDueAt()).isEqualTo(due);

        // Asked again, twice: the second takes the first one's place, and approving it moves the deadline.
        Instant wanted = due.plus(5, ChronoUnit.DAYS);
        tasks.requestExtension(task.externalId(), wanted.plus(9, ChronoUnit.DAYS), "a", false, List.of(verifier), asker);
        tasks.requestExtension(task.externalId(), wanted, "b", false, List.of(verifier), asker);
        assertThat(unread(verifier, "TASK_EXTENSION_REQUESTED")).isEqualTo(1);
        var waiting = tasks.pendingExtensions().stream().filter(e -> e.task().id() == task.id()).toList();
        assertThat(waiting).singleElement().extracting("requestedDueAt").isEqualTo(wanted);
        mockMvc.perform(decide(task, waiting.getFirst().id(), true, null, outsider)).andExpect(flash().attributeExists("imsSuccess"));
        assertThat(tasks.getByExternalId(task.externalId())).satisfies(t -> {
            assertThat(t.currentDueAt()).isEqualTo(wanted);
            assertThat(t.originalDueAt()).isEqualTo(due);
        });
    }

    @Test
    @DisplayName("With no verifier the request goes to the administrators; the deadline moved or the task done settles it")
    void extensionRequestsDoNotOutliveTheirReason() throws Exception {
        Instant due = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        WorkTaskDTO task = action("بدون صحه‌سنج", null, due);
        int asker = insider.getId();
        mockMvc.perform(extend(task, insider)).andExpect(status().is3xxRedirection());
        assertThat(unread(admin.getId(), "TASK_EXTENSION_REQUESTED")).isEqualTo(1);
        // Another unit's verifier is neither told nor shown it.
        assertThat(unread(outsider.getId(), "TASK_EXTENSION_REQUESTED")).isZero();
        int request = tasks.extensionsOf(task.id()).getFirst().getId();
        assertThat(inbox(outsider)).doesNotContain("/extensions/" + request + "/decide");
        mockMvc.perform(decide(task, request, true, null, outsider)).andExpect(status().isForbidden());

        mockMvc.perform(extend(task, admin)).andExpect(status().is3xxRedirection());
        assertThat(tasks.extensionsOf(task.id())).extracting("status").containsExactlyInAnyOrder("SUPERSEDED", "APPROVED");
        assertThat(unread(asker, "TASK_EXTENSION_DECIDED")).isEqualTo(1);
        assertThat(unread(admin.getId(), "TASK_EXTENSION_REQUESTED")).isZero();

        // A delegate does the task too: their own request is not theirs to answer, verifying permission or not.
        tasks.delegateTask(task.externalId(), outsider.getId(), null, asker, false);
        units.addGrant(roleRepository.findByRoleNameIgnoreCase(outsider.getRoles().iterator().next().getRoleName())
                .orElseThrow().getId(), unit.id(), false, "WRITE", admin.getId());
        mockMvc.perform(extend(task, outsider)).andExpect(status().is3xxRedirection());
        assertThat(tasks.pendingExtensions()).filteredOn(e -> e.task().id() == task.id()).hasSize(1);

        tasks.submitTask(task.externalId(), "انجام شد", null, asker, false);
        tasks.verifyTask(task.externalId(), true, null, true, null, admin.getId(), true);
        assertThat(tasks.pendingExtensions()).filteredOn(e -> e.task().id() == task.id()).isEmpty();
        assertThat(tasks.extensionsOf(task.id())).extracting("status").doesNotContain("PENDING");
    }

    @Test
    @DisplayName("The navigation bar's count is the inbox's length, a delegated task included")
    void inboxCountAgreesWithTheInbox() {
        var kase = capa.createManual("IMPROVEMENT", "NONE", "LOW", "بهبود", "شرح", null, unit.id(),
                admin.getId(), null, null, false, ImsConfidentiality.ORDINARY, admin.getId());
        for (int i = 0; i < 3; i++) {
            var task = capa.addActionTask(kase.externalId(), "اقدام " + i, null, insider.getId(), outsider.getId(),
                    WorkTaskPriority.LOW, null, admin.getId());
            if (i == 0) tasks.delegateTask(task.externalId(), outsider.getId(), null, insider.getId(), false);
            if (i == 1) tasks.submitTask(task.externalId(), "ok", null, insider.getId(), false);
        }
        for (User person : List.of(admin, insider, outsider)) {
            assertThat(tasks.countOpenInbox(person.getId())).isEqualTo(tasks.listInbox(person.getId()).size());
        }
        assertThat(tasks.countOpenInbox(outsider.getId())).isEqualTo(2);
    }

    @Test
    @DisplayName("An obsolete document leaves nothing on its way: no open step, no task, and no draft that could revive it")
    void obsoleteEndsWhatWasOnItsWay() {
        var doc = published("سند منسوخ");
        documents.addRevision(doc.externalId(), null, "بازنگری", admin.getId());
        var draft = documents.listRevisions(doc.externalId(), admin.getId()).getFirst();
        documents.sendDraftToImsCheck(doc.externalId(), draft.externalId(), null, admin.getId());
        documents.submitRevisionForReview(doc.externalId(), draft.externalId(), "SEQUENTIAL",
                List.of(new ImsControlledDocumentService.ApproverSpec(insider.getId(), "بازبین")), admin.getId());
        assertThat(documents.listPendingApprovalsForUser(insider.getId())).hasSize(1);

        documents.markObsolete(doc.externalId(), "جایگزین شد", admin.getId());
        entityManager.flush();

        assertThat(documents.listRevisions(doc.externalId(), admin.getId()))
                .extracting(ImsControlledDocumentService.RevisionDTO::status).containsOnly("OBSOLETE");
        assertThat(documents.listPendingApprovalsForUser(insider.getId())).isEmpty();
        assertThat(tasks.countOpenInbox(insider.getId())).isZero();
        assertThat(tasks.hasOpenTasks(ImsControlledDocumentService.SUBJECT_TYPE, doc.id())).isFalse();
        assertThatThrownBy(() -> documents.publishRevision(doc.externalId(), draft.externalId(), null, admin.getId()))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("The signed copy names who decided, and reading a file to sign it is nobody's download")
    void signedByWhoDecided() throws Exception {
        var doc = documents.createWithUpload("WI", null, "دستورالعمل", unit.id(), "d.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(sampleDocx()), 12, ImsConfidentiality.ORDINARY, admin.getId());
        var rev = documents.listRevisions(doc.externalId(), admin.getId()).getFirst();
        documents.sendDraftToImsCheck(doc.externalId(), rev.externalId(), null, admin.getId());
        documents.submitRevisionForReview(doc.externalId(), rev.externalId(), "SEQUENTIAL",
                List.of(new ImsControlledDocumentService.ApproverSpec(insider.getId(), "بازبین")), admin.getId());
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
        jdbc.update("UPDATE ims_document_revision SET created_by_user_id = ? WHERE id = ?", insider.getId(), draft.id());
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
        var template = templates.createTemplate("SCOPE_" + TestData.nextSequence(), "فرم", null, "FR", null, unit.id(),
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
        String stored = jdbc.queryForObject("SELECT data_json::text FROM ims_form_submission ORDER BY id DESC LIMIT 1", String.class);
        assertThat(stored).contains("پیچ").doesNotContain("injected").doesNotContain("ساختگی");
    }

    @Test
    @DisplayName("A signature image is shown to its owner and the administrator, not to whoever may open the documents")
    void signatureIsItsOwners() throws Exception {
        String path = "/ims/signatures/" + insider.getId() + "/image";
        mockMvc.perform(get(path).with(user(principal(outsider, PermissionEnum.IMS_DOCUMENT_PAGE))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(path).with(user(principal(insider, PermissionEnum.IMS_DOCUMENT_PAGE))))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(path).with(user(principal(admin, PermissionEnum.ADMIN)))).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------

    private static void refused(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(AccessDeniedException.class);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder extend(WorkTaskDTO task, User who) {
        return post("/ims/tasks/{id}/extend", task.externalId()).param("newDueDate", "2030-01-01").param("reason", "نیاز به زمان")
                .with(csrf()).with(user(principal(who, PermissionEnum.IMS_TASK_ACTION)));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder decide(
            WorkTaskDTO task, int request, boolean approved, String note, User who) {
        var post = post("/ims/tasks/{id}/extensions/{e}/decide", task.externalId(), request)
                .param("approved", String.valueOf(approved)).with(csrf())
                .with(user(principal(who, PermissionEnum.IMS_CAPA_VERIFY)));
        return note == null ? post : post.param("note", note);
    }

    private WorkTaskDTO action(String title, Integer verifier, Instant due) {
        var kase = capa.createManual("NONCONFORMITY", "MIN", "LOW", title, "شرح", null, unit.id(),
                admin.getId(), null, null, false, ImsConfidentiality.ORDINARY, admin.getId());
        return capa.addActionTask(kase.externalId(), title, null, insider.getId(), verifier,
                WorkTaskPriority.MEDIUM, due, admin.getId());
    }

    private String caseOf(WorkTaskDTO task) {
        entityManager.flush();
        return jdbc.queryForObject("SELECT external_id FROM ims_action_case WHERE id = ?", String.class, task.subjectId());
    }

    private String inbox(User who) throws Exception {
        return mockMvc.perform(get("/ims/inbox").with(user(principal(who, PermissionEnum.IMS_INBOX_PAGE,
                PermissionEnum.IMS_CAPA_VERIFY)))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private long unread(int userId, String kind) {
        return notifications.listForUser(userId, true, 100).stream().filter(n -> n.kind().toString().equals(kind)).count();
    }

    private void submit(ImsFormTemplateService.TemplateDTO template, List<Map<String, String>> rows) {
        templates.submitForm(template.externalId(), "ثبت", Map.of(), Map.of("items", rows), null, null, admin.getId());
    }

    private ImsControlledDocumentService.ControlledDocumentDTO published(String title) {
        var doc = documents.createWithUpload("WI", null, title, unit.id(), "d.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(sampleDocx()), 12, ImsConfidentiality.ORDINARY, admin.getId());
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

package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsServiceImpl;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.DocControlExcelExportService;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateEngine;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService.ApproverSpec;
import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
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

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The confidentiality of a controlled document is asked of everybody, whatever brings them to it (issue 153): an
 * assignment, the coordinator's part and the publisher's are none of them a clearance. Whoever is not cleared cannot be
 * chosen as an approver, cannot read or handle the document, and is not told of it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DocControlClearanceTest extends DatabaseSupport {

    private static final String TITLE = "محرمانه‌ترین دستورالعمل";

    @Autowired private MockMvc mockMvc;
    @Autowired private ControlledDocumentService documents;
    @Autowired private DocControlExcelExportService excel;
    @Autowired private OrgUnitService units;
    @Autowired private AppSettingService settings;
    @Autowired private DocxTemplateEngine docx;
    @Autowired private UserDetailsServiceImpl userDetails;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private EntityManager entityManager;
    @Autowired private JdbcTemplate jdbc;

    private User admin;
    private User author;
    private User clearedManager;
    private User manager;
    private User clearedApprover;
    private User approver;
    private Role clearance;
    private OrgUnitService.OrgUnitDTO unit;

    @BeforeEach
    void setUp() {
        int seq = TestData.nextSequence();
        Role adminRole = roles.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName()).orElseGet(() -> {
            Role role = new Role();
            role.setRoleName(FixedRole.ADMIN.roleName());
            return roles.save(role);
        });
        Role staff = role("STAFF_" + seq, EnumSet.of(PermissionEnum.DOC_CONTROL_DASHBOARD_PAGE, PermissionEnum.DOC_CONTROL_INBOX_PAGE,
                PermissionEnum.DOC_CONTROL_SUBMIT_DRAFT));
        Role managing = role("MANAGING_" + seq, EnumSet.of(PermissionEnum.DOC_CONTROL_DASHBOARD_PAGE, PermissionEnum.DOC_CONTROL_INBOX_PAGE,
                PermissionEnum.DOC_CONTROL_DOCUMENT_PAGE, PermissionEnum.DOC_CONTROL_DOCUMENT_MANAGE, PermissionEnum.DOC_CONTROL_DOCUMENT_PUBLISH));
        clearance = role("CLEARED_" + seq, EnumSet.of(PermissionEnum.DOC_CONTROL_READ_CONFIDENTIAL));

        admin = person(adminRole);
        settings.createAndSelectDocControlRootFolder("IMS_ROOT_" + seq, admin.getId());
        unit = units.create("CLR" + seq, "واحد_" + seq, null, admin.getId());
        author = person(staff, clearance);
        author.setOrgUnitId(unit.id());
        users.save(author);
        clearedManager = person(managing, clearance);
        manager = person(managing);
        clearedApprover = person(staff, clearance);
        approver = person(staff);
        flush();
    }

    @Test
    @DisplayName("somebody not cleared cannot be chosen as an approver - when the review starts, added to it, or put in another's place")
    void whoIsNotClearedIsNotAnApprover() {
        Doc doc = sent(Confidentiality.CONFIDENTIAL);
        refusedWith("docControl.error.approverNotCleared", () -> documents.submitRevisionForReview(doc.id(), doc.rev(),
                List.of(new ApproverSpec(approver.getId(), "بازبین")), clearedManager.getId()));

        Doc started = inReview();
        refusedWith("docControl.error.approverNotCleared", () -> documents.addApproverStep(started.id(), started.rev(),
                approver.getId(), "بازبین", clearedManager.getId()));
        String step = documents.listPendingApprovalsForUser(clearedApprover.getId()).getFirst().stepExternalId();
        refusedWith("docControl.error.approverNotCleared", () -> documents.replaceApproverStep(started.id(), started.rev(), step,
                approver.getId(), "مرخصی", clearedManager.getId()));

        assertThat(documents.searchApprovers(started.id(), approver.getUsername(), 20, clearedManager.getId())).isEmpty();
        assertThat(documents.searchApprovers(started.id(), clearedApprover.getUsername(), 20, clearedManager.getId()))
                .extracting(found -> found.id()).containsExactly(clearedApprover.getId());
        Doc ordinary = sent(Confidentiality.ORDINARY);
        assertThat(documents.searchApprovers(ordinary.id(), approver.getUsername(), 20, manager.getId())).hasSize(1);
        documents.submitRevisionForReview(ordinary.id(), ordinary.rev(), List.of(new ApproverSpec(approver.getId(), "بازبین")), manager.getId());
        assertThat(documents.listPendingApprovalsForUser(approver.getId())).as("an ordinary document asks for no clearance").hasSize(1);
    }

    @Test
    @DisplayName("a manager not cleared for it neither reads nor handles the document, whatever step it stands at")
    void aManagerNotClearedIsKeptOut() {
        int uncleared = manager.getId();
        Doc sent = sent(Confidentiality.CONFIDENTIAL);
        denied(() -> documents.submitRevisionForReview(sent.id(), sent.rev(), List.of(new ApproverSpec(uncleared, "خودم")), uncleared));
        denied(() -> documents.returnRevisionToDraft(sent.id(), sent.rev(), "برگشت", uncleared));
        denied(() -> documents.handOverDraft(sent.id(), sent.rev(), clearedApprover.getId(), "جابه‌جایی", uncleared));

        Doc review = inReview();
        String step = documents.listPendingApprovalsForUser(clearedApprover.getId()).getFirst().stepExternalId();
        denied(() -> documents.addApproverStep(review.id(), review.rev(), uncleared, "خودم", uncleared));
        denied(() -> documents.replaceApproverStep(review.id(), review.rev(), step, uncleared, "خودم", uncleared));
        denied(() -> documents.removeApproverStep(review.id(), review.rev(), step, "حذف", uncleared));
        denied(() -> documents.approveRevision(review.id(), review.rev(), null, uncleared));
        denied(() -> documents.generateSignedDocx(review.id(), review.rev(), uncleared));
        denied(() -> documents.publishRevision(review.id(), review.rev(), null, uncleared));
        denied(() -> documents.markObsolete(review.id(), "منسوخ", uncleared));
        denied(() -> documents.getByExternalId(review.id(), uncleared));
        denied(() -> documents.openDocument(review.id(), uncleared));
        denied(() -> documents.listRevisions(review.id(), uncleared));
        denied(() -> documents.downloadRevision(review.id(), review.rev(), false, uncleared));
        denied(() -> documents.searchApprovers(review.id(), "", 20, uncleared));

        // And the cleared one goes on to the end, as before.
        documents.decideApprovalStep(review.id(), review.rev(), step, true, "خوب", clearedApprover.getId());
        documents.publishRevision(review.id(), review.rev(), null, clearedManager.getId());
        assertThat(documents.listRevisions(review.id(), clearedManager.getId()).getFirst().status()).isEqualTo("EFFECTIVE");
    }

    @Test
    @DisplayName("nobody who is not cleared is told of the document: no task, no notification, nothing in the inbox or its Excel")
    void nobodyElseIsTold() throws Exception {
        Doc doc = inReview();
        String step = documents.listPendingApprovalsForUser(clearedApprover.getId()).getFirst().stepExternalId();
        documents.decideApprovalStep(doc.id(), doc.rev(), step, false, "ایراد محرمانه", clearedApprover.getId());
        assertThat(told(clearedManager)).as("the cleared manager is").isPositive();
        assertThat(told(manager)).isZero();
        assertThat(documents.listDocumentInboxItemsForUser(manager.getId())).isEmpty();
        assertThat(documents.listDocumentInboxItemsForUser(clearedManager.getId())).isNotEmpty();

        documents.returnRevisionToDraft(doc.id(), doc.rev(), "اصلاح", clearedManager.getId());
        documents.sendDraftToImsCheck(doc.id(), doc.rev(), null, author.getId());
        documents.submitRevisionForReview(doc.id(), doc.rev(), List.of(new ApproverSpec(clearedApprover.getId(), "بازبین")), clearedManager.getId());
        documents.decideApprovalStep(doc.id(), doc.rev(), documents.listPendingApprovalsForUser(clearedApprover.getId()).getFirst().stepExternalId(),
                true, null, clearedApprover.getId());
        assertThat(told(manager)).as("nor of its approval, waiting for a publisher").isZero();
        mockMvc.perform(get("/document-control/inbox").with(user(userDetails.loadUserByUsername(manager.getUsername()))))
                .andExpect(status().isOk()).andExpect(content().string(not(containsString(TITLE))));
    }

    @Test
    @DisplayName("an approver whose clearance was taken since: refused, nothing of the document in their inbox, and replaced by a manager")
    void theClearanceTakenAway() throws Exception {
        Doc doc = inReview();
        String step = documents.listPendingApprovalsForUser(clearedApprover.getId()).getFirst().stepExternalId();
        takeClearanceFrom(clearedApprover);

        denied(() -> documents.decideApprovalStep(doc.id(), doc.rev(), step, true, null, clearedApprover.getId()));
        denied(() -> documents.downloadRevision(doc.id(), doc.rev(), false, clearedApprover.getId()));
        assertThat(documents.openDocument(doc.id(), clearedApprover.getId())).as("told that it is no longer theirs").isEmpty();
        assertThat(documents.listPendingApprovalsForUser(clearedApprover.getId())).isEmpty();
        assertThat(inFlightWithoutClearance()).containsExactly(clearedApprover.getUsername());

        User other = person(clearance);
        flush();
        documents.replaceApproverStep(doc.id(), doc.rev(), step, other.getId(), "مجوز ندارد", clearedManager.getId());
        assertThat(documents.listPendingApprovalsForUser(other.getId())).hasSize(1);
        assertThat(inFlightWithoutClearance()).isEmpty();
    }

    @Test
    @DisplayName("a later stage's approver who lost the clearance before their turn: the managers are told, not they")
    void theirTurnComesWithoutTheClearance() {
        User second = person(clearance);
        Doc doc = sent(Confidentiality.CONFIDENTIAL);
        documents.submitRevisionForReview(doc.id(), doc.rev(), "SEQUENTIAL", List.of(
                new ApproverSpec(clearedApprover.getId(), "بازبین", 1, "ALL"), new ApproverSpec(second.getId(), "مدیر", 2, "ALL")), clearedManager.getId());
        takeClearanceFrom(second);
        long before = told(clearedManager);
        documents.decideApprovalStep(doc.id(), doc.rev(), documents.listPendingApprovalsForUser(clearedApprover.getId()).getFirst().stepExternalId(),
                true, null, clearedApprover.getId());
        flush();
        assertThat(told(second)).isZero();
        assertThat(told(clearedManager)).isGreaterThan(before);
        assertThat(documents.listRevisions(doc.id(), clearedManager.getId()).getFirst().status()).as("waiting, not passed over").isEqualTo("IN_REVIEW");
    }

    @Test
    @DisplayName("no manager is cleared: the administrators are told, so the document does not stand still unseen")
    void nobodyIsCleared() {
        takeClearanceFrom(clearedManager);
        long before = told(admin);
        sent(Confidentiality.CONFIDENTIAL);
        flush();
        assertThat(told(admin)).isGreaterThan(before);
        assertThat(told(manager)).isZero();
    }

    @Test
    @DisplayName("a document returned to an author who is not cleared any more: the managers are told, who can hand it over, and not the author (issue 153)")
    void returnedToAnAuthorNoLongerCleared() {
        Doc doc = sent(Confidentiality.CONFIDENTIAL);
        takeClearanceFrom(author);
        long before = told(author);
        long managers = told(clearedManager);
        documents.returnRevisionToDraft(doc.id(), doc.rev(), "دلیل محرمانه", clearedManager.getId());
        assertThat(told(author)).isEqualTo(before);
        assertThat(told(admin) + told(clearedManager)).isGreaterThan(managers);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification WHERE recipient_user_id = ? AND body LIKE '%محرمانه%'",
                Long.class, author.getId())).isZero();
    }

    @Test
    @DisplayName("a manager who loses the clearance loses the pooled work on what they may no longer read, and that only (issue 153)")
    void pooledWorkGoesWithTheClearance() {
        sent(Confidentiality.CONFIDENTIAL);
        sent(Confidentiality.ORDINARY);
        assertThat(openTasks(clearedManager)).isEqualTo(2);
        takeClearanceFrom(clearedManager);
        documents.withdrawFromUncleared(new com.hnp.filemanagement.identity.domain.UserService.RolesChanged(clearedManager.getId(), admin.getId()));
        assertThat(openTasks(clearedManager)).isEqualTo(1);
    }

    private long openTasks(User person) {
        flush();
        return jdbc.queryForObject("SELECT count(*) FROM work_task WHERE assignee_user_id = ? AND status = 'OPEN'", Long.class, person.getId());
    }

    // ---------------------------------------------------------------- helpers

    private record Doc(String id, String rev) {
    }

    /** A document its author sent to the managers. */
    private Doc sent(Confidentiality level) {
        var created = documents.createWithUpload("WI", null, TITLE, unit.id(), "one.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                DocControlContent.of(docx.createSimpleRtlDocx("متن", "v1", Map.of(), null, null)), 12, level, author.getId());
        String rev = documents.listRevisions(created.externalId(), author.getId()).getFirst().externalId();
        documents.sendDraftToImsCheck(created.externalId(), rev, null, author.getId());
        return new Doc(created.externalId(), rev);
    }

    private Doc inReview() {
        Doc doc = sent(Confidentiality.CONFIDENTIAL);
        documents.submitRevisionForReview(doc.id(), doc.rev(), List.of(new ApproverSpec(clearedApprover.getId(), "بازبین")), clearedManager.getId());
        flush();
        return doc;
    }

    /** The query docs/document-control.md gives an operator before the upgrade, run as it is written there. */
    private List<String> inFlightWithoutClearance() throws Exception {
        String manual = java.nio.file.Files.readString(java.nio.file.Path.of("docs/document-control.md"));
        int from = manual.indexOf("```sql\n-- Approvals in progress") + "```sql\n".length();
        assertThat(from).isGreaterThan(10);
        flush();
        return jdbc.query(manual.substring(from, manual.indexOf("```", from)).replace("\r", ""), (rows, n) -> rows.getString("username"));
    }

    /** The tasks and notifications the person holds. */
    private long told(User person) {
        flush();
        return jdbc.queryForObject("SELECT (SELECT count(*) FROM work_task WHERE assignee_user_id = ?)"
                + " + (SELECT count(*) FROM notification WHERE recipient_user_id = ?)", Long.class, person.getId(), person.getId());
    }

    private void takeClearanceFrom(User person) {
        flush();
        User stored = users.findById(person.getId()).orElseThrow();
        stored.getRoles().removeIf(role -> role.getId().equals(clearance.getId()));
        users.save(stored);
        flush();
    }

    private User person(Role... held) {
        User person = TestData.user();
        person.setRoles(new HashSet<>(Set.of(held)));
        return users.save(person);
    }

    private Role role(String name, Set<PermissionEnum> held) {
        Role role = new Role();
        role.setRoleName(name);
        for (PermissionEnum each : held) {
            Permission permission = permissions.findByPermissionName(each).orElseGet(() -> permissions.save(TestData.permission(each)));
            role.getPermissions().add(permission);
        }
        return roles.save(role);
    }

    private void flush() {
        entityManager.flush();
        entityManager.clear();
    }

    private static void denied(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(AccessDeniedException.class);
    }

    private static void refusedWith(String code, ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(InvalidDataException.class,
                refusal -> assertThat(refusal.getMessageCode()).contains(code));
    }
}

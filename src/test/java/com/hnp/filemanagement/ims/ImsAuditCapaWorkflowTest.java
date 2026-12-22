package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.ImsRecordEventService;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskPriority;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import com.hnp.filemanagement.task.domain.WorkTaskStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * End-to-end ISO 19011 Audit + ISO 9001 §10.2 CAPA + WorkTask independence & effectiveness tests.
 */
@SpringBootTest
@Transactional
class ImsAuditCapaWorkflowTest extends DatabaseSupport {

    @Autowired private ImsAuditService auditService;
    @Autowired private ImsCapaService capaService;
    @Autowired private WorkTaskService workTaskService;
    @Autowired private OrgUnitService orgUnitService;
    @Autowired private ImsRecordEventService eventService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private FolderRepository folderRepository;
    @Autowired private TagGroupRepository tagGroupRepository;

    private User leadAuditor;
    private User executor;
    private User verifier;
    @Autowired private com.hnp.filemanagement.settings.domain.AppSettingService settings;
    private Folder reportFolder;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));
        leadAuditor = saveUser(adminRole, "lead" + TestData.nextSequence());
        executor = saveUser(adminRole, "exec" + TestData.nextSequence());
        verifier = saveUser(adminRole, "verif" + TestData.nextSequence());

        settings.createAndSelectImsRootFolder("AUD_" + TestData.nextSequence(), leadAuditor.getId());
        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, leadAuditor).subCategory();
        reportFolder = FolderFixture.tag(folderRepository, sub, leadAuditor, "reports" + TestData.nextSequence());
    }

    @Test
    @DisplayName("full ISO 19011 audit -> frozen .docx report -> idempotent CAPA -> independent verification -> effectiveness & reopen")
    void endToEndAuditAndCapaLifecycle() {
        OrgUnitService.OrgUnitDTO unit = orgUnitService.create("PRD" + TestData.nextSequence(), "تولید", null, leadAuditor.getId());

        // 1. Programme -> Submit -> Approve -> In Progress
        var prog = auditService.createProgramme(1405, "INTERNAL", "ممیزی سالانه ۱۴۰۵", "کل خط تولید",
                "ارزیابی انطباق با ISO 9001", unit.id(), leadAuditor.getId(),
                LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 30),
                ImsConfidentiality.ORDINARY, leadAuditor.getId());
        auditService.transitionProgramme(prog.externalId(), "SUBMITTED", null, leadAuditor.getId());
        auditService.transitionProgramme(prog.externalId(), "APPROVED", "تصویب مدیریت", leadAuditor.getId());

        // 2. Session & Findings (MAJ + REFERENCE + PO)
        var session = auditService.createSession(prog.externalId(), "جلسه ممیزی تولید", unit.id(),
                leadAuditor.getId(), null, LocalDate.of(2026, 12, 22), "خلاصه", leadAuditor.getId());
        var maj = auditService.createFinding(session.externalId(), "MAJ", null,
                "نبود کالیبراسیون ابزار اندازه‌گیری", "دستگاه شماره ۲ بدون برچسب کالیبراسیون معتبر بود.",
                "بند 7.1.5", "بازدید میدانی", ImsConfidentiality.ORDINARY, leadAuditor.getId());
        var ref = auditService.createFinding(session.externalId(), "REFERENCE", null,
                "ارجاع به گزارش سال قبل", "مطابق گزارش ۱۴۰۴", null, null,
                ImsConfidentiality.ORDINARY, leadAuditor.getId());

        // ISO rule: REFERENCE is NOT counted as a nonconformity
        var refreshedSession = auditService.getSession(session.externalId(), leadAuditor.getId());
        assertThat(refreshedSession.findingCount()).isEqualTo(2);
        assertThat(refreshedSession.nonconformityCount()).isEqualTo(1);

        // Approve MAJ finding and amend with mandatory reason
        auditService.submitFinding(maj.externalId(), leadAuditor.getId());
        auditService.reviewFinding(maj.externalId(), true, "تأیید سرممیز", leadAuditor.getId());
        auditService.amendApprovedFinding(maj.externalId(),
                "دستگاه شماره ۲ و ۳ بدون برچسب کالیبراسیون معتبر بودند.", "اصلاح شماره دستگاه", leadAuditor.getId());
        assertThat(eventService.historyOf(ImsAuditService.SUBJECT_FINDING, maj.id()))
                .extracting(ImsRecordEventService.EventDTO::command).contains("AMEND");

        // Issue frozen Audit Report Revision stored as .docx in DMS!
        var reportRev = auditService.issueReportRevision(session.externalId(), "FR-IMS-AUD-001",
                "صدور اولیه", reportFolder.getId(), leadAuditor.getId());
        assertThat(reportRev.revisionNumber()).isEqualTo(1);
        assertThat(reportRev.fileRef()).isNotNull();
        assertThat(reportRev.fileRef().folderPath()).contains("Audit-Reports");
        assertThat(reportRev.fileRef().accessible()).isTrue();
        assertThat(reportRev.fileRef().fileName()).endsWith(".docx");

        // Re-issuing report requires a reason
        assertThatThrownBy(() -> auditService.issueReportRevision(session.externalId(), "FR-IMS-AUD-001",
                "", reportFolder.getId(), leadAuditor.getId()))
                .isInstanceOf(InvalidDataException.class);

        // 3. Idempotent CAPA from approved MAJ finding (and refused for REFERENCE)
        auditService.reviewFinding(ref.externalId(), true, "ok", leadAuditor.getId());
        assertThatThrownBy(() -> capaService.createFromFinding(ref.externalId(), executor.getId(), null, leadAuditor.getId()))
                .isInstanceOf(BusinessException.class);

        var capa1 = capaService.createFromFinding(maj.externalId(), executor.getId(), LocalDate.of(2027, 1, 15), leadAuditor.getId());
        var capa2 = capaService.createFromFinding(maj.externalId(), executor.getId(), LocalDate.of(2027, 1, 15), leadAuditor.getId());
        assertThat(capa2.id()).isEqualTo(capa1.id()); // CAPA-AC-01 idempotency!

        // Conservative ISO guard: nonconformity CANNOT be closed with NO_ACTION_REQUIRED
        assertThatThrownBy(() -> capaService.transition(capa1.externalId(), "NO_ACTION_REQUIRED", "نیازی نیست", leadAuditor.getId()))
                .isInstanceOf(BusinessException.class);

        // Root cause + Action Task + Verifier Independence (SEC-06)
        capaService.addRootCause(capa1.externalId(), "5-WHY", "نبود برنامه یادآوری دوره‌ای کالیبراسیون", executor.getId());
        Instant originalDue = Instant.now().plus(7, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        WorkTaskDTO task = capaService.addActionTask(capa1.externalId(), "انجام کالیبراسیون و ثبت تقویم",
                "کالیبره کردن هر دو دستگاه", executor.getId(), verifier.getId(),
                WorkTaskPriority.HIGH, originalDue, leadAuditor.getId());

        // Deadline extension keeps originalDueAt unchanged while updating currentDueAt
        Instant extendedDue = originalDue.plus(5, ChronoUnit.DAYS);
        WorkTaskDTO extended = workTaskService.requestExtension(task.externalId(), extendedDue,
                "تأخیر آزمایشگاه همکار", true, List.of(), leadAuditor.getId());
        assertThat(extended.originalDueAt()).isEqualTo(originalDue);
        assertThat(extended.currentDueAt()).isEqualTo(extendedDue);

        // Executor submits task
        workTaskService.submitTask(task.externalId(), "کالیبراسیون انجام شد", "/ims/inbox", executor.getId(), false);

        assertThat(workTaskService.listInbox(executor.getId())).extracting(WorkTaskDTO::id).doesNotContain(task.id());
        assertThat(workTaskService.listInbox(verifier.getId())).extracting(WorkTaskDTO::id).contains(task.id());
        assertThat(workTaskService.recentActions(executor.getId())).extracting(WorkTaskDTO::id).contains(task.id());

        // Executor CANNOT verify their own task (SEC-06 independence)!
        assertThatThrownBy(() -> workTaskService.verifyTask(task.externalId(), true, "خودم تأیید کردم",
                true, "/ims/inbox", executor.getId(), true))
                .isInstanceOf(InvalidDataException.class);

        // Cannot run effectiveness while task is still unverified
        assertThatThrownBy(() -> capaService.recordEffectiveness(capa1.externalId(), "EFFECTIVE", 90, null, "ok", verifier.getId()))
                .isInstanceOf(BusinessException.class);

        // Independent verifier approves task
        WorkTaskDTO verified = workTaskService.verifyTask(task.externalId(), true, "گواهی کالیبراسیون بررسی شد",
                true, "/ims/inbox", verifier.getId(), false);
        assertThat(verified.status()).isEqualTo(WorkTaskStatus.VERIFIED);
        assertThat(workTaskService.listInbox(verifier.getId())).extracting(WorkTaskDTO::id).doesNotContain(task.id());
        assertThat(workTaskService.recentActions(verifier.getId())).extracting(WorkTaskDTO::id).contains(task.id());

        // Round 1 effectiveness: INEFFECTIVE -> reopens case preserving round 1
        var round1 = capaService.recordEffectiveness(capa1.externalId(), "INEFFECTIVE", 40, null, "تکرار خطا", verifier.getId());
        assertThat(round1.roundNumber()).isEqualTo(1);
        assertThat(capaService.getByExternalId(capa1.externalId(), leadAuditor.getId()).status()).isEqualTo("REOPENED");

        // Score below threshold (70%) cannot be marked EFFECTIVE
        assertThatThrownBy(() -> capaService.recordEffectiveness(capa1.externalId(), "EFFECTIVE", 55, null, "کم", verifier.getId()))
                .isInstanceOf(InvalidDataException.class);

        // Round 2 effectiveness: EFFECTIVE (88%) -> closes case cleanly!
        var round2 = capaService.recordEffectiveness(capa1.externalId(), "EFFECTIVE", 88, null, "کاملاً مؤثر", verifier.getId());
        assertThat(round2.roundNumber()).isEqualTo(2);
        assertThat(capaService.getByExternalId(capa1.externalId(), leadAuditor.getId()).status()).isEqualTo("CLOSED");
        assertThat(capaService.listAssessments(capa1.externalId(), leadAuditor.getId())).hasSize(2);
    }

    private User saveUser(Role role, String username) {
        User u = TestData.user();
        u.setUsername(username);
        u.getRoles().add(role);
        return userRepository.save(u);
    }
}

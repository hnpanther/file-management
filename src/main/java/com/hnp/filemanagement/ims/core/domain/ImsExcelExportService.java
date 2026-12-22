package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.ims.document.domain.ImsDocumentOrder;
import com.hnp.filemanagement.ims.audit.domain.ImsAuditService;
import com.hnp.filemanagement.ims.capa.domain.ImsCapaService;
import com.hnp.filemanagement.ims.core.web.ImsPagination;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.document.domain.ImsFormTemplateService;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.task.domain.WorkTaskDTO;
import com.hnp.filemanagement.task.domain.WorkTaskService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Generates RTL Excel ({@code .xlsx}) exports for every IMS list screen while preserving viewer
 * authorization scopes and active search/filter parameters.
 */
@Service
@Transactional(readOnly = true)
public class ImsExcelExportService {

    private final ImsControlledDocumentService documentService;
    private final ImsAuditService auditService;
    private final ImsCapaService capaService;
    private final ImsFormTemplateService templateService;
    private final OrgUnitService orgUnitService;
    private final ImsStandardService standardService;
    private final ImsCalendarService calendarService;
    private final WorkTaskService workTaskService;
    private final ImsIdentityPort identityPort;
    private final JalaliDate jalaliDate;

    public ImsExcelExportService(ImsControlledDocumentService documentService,
                                 ImsAuditService auditService,
                                 ImsCapaService capaService,
                                 ImsFormTemplateService templateService,
                                 OrgUnitService orgUnitService,
                                 ImsStandardService standardService,
                                 ImsCalendarService calendarService,
                                 WorkTaskService workTaskService,
                                 ImsIdentityPort identityPort,
                                 JalaliDate jalaliDate) {
        this.documentService = documentService;
        this.auditService = auditService;
        this.capaService = capaService;
        this.templateService = templateService;
        this.orgUnitService = orgUnitService;
        this.standardService = standardService;
        this.calendarService = calendarService;
        this.workTaskService = workTaskService;
        this.identityPort = identityPort;
        this.jalaliDate = jalaliDate;
    }

    public byte[] exportControlledDocuments(int principalId, String q, String status, Integer unitId,
                                            ImsDocumentOrder order) {
        List<ImsControlledDocumentService.ControlledDocumentDTO> items = documentService.listVisible(principalId).stream()
                .filter(d -> status == null || status.isBlank() || status.equalsIgnoreCase(d.status()))
                .filter(d -> unitId == null || unitId.equals(d.ownerUnitId()))
                .filter(d -> ImsPagination.matches(q, d.code(), d.title(), d.ownerUnitName(), d.documentType(), d.status()))
                .sorted(order.byRegistration())
                .toList();

        List<String> headers = List.of("کد یکتا", "نوع سند", "عنوان سند", "واحد مالک",
                "نسخه نافذ", "تاریخ نفوذ", "دوره بازنگری (ماه)", "بازنگری بعدی", "وضعیت", "محرمانگی", "تاریخ ثبت");
        List<List<String>> rows = items.stream().map(d -> List.of(
                nvl(d.code()), nvl(d.documentType()), nvl(d.title()), nvl(d.ownerUnitName()),
                nvl(d.effectiveRevisionLabel()), fmtDate(d.effectiveFrom()),
                String.valueOf(d.reviewCycleMonths()), fmtDate(d.nextReviewDate()),
                nvl(d.status()), d.confidentiality() != null ? d.confidentiality().name() : "",
                fmtInstant(d.createdAt())
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("اسناد کنترل‌شده", headers, rows);
    }

    public byte[] exportApprovedDocuments(int principalId, Integer unitId, boolean allUnits,
                                          String documentType, String q, ImsDocumentOrder order) {
        Integer userUnitId = identityPort.findUser(principalId).map(ImsIdentityPort.UserSummary::orgUnitId).orElse(null);
        boolean isAdminOrManager = identityPort.isAdmin(principalId)
                || identityPort.hasAuthority(principalId, "IMS_DOCUMENT_MANAGE")
                || identityPort.hasAuthority(principalId, "IMS_DOCUMENT_PUBLISH");
        Integer effectiveUnitFilter = unitId;
        if (effectiveUnitFilter == null && !allUnits && !isAdminOrManager && userUnitId != null) {
            effectiveUnitFilter = userUnitId;
        }
        List<ImsControlledDocumentService.ControlledDocumentDTO> items =
                documentService.listApprovedForViewer(principalId, effectiveUnitFilter, documentType, q).stream()
                        .sorted(order.byEffect()).toList();

        List<String> headers = List.of("کد یکتا", "نوع سند", "عنوان سند", "واحد مالک",
                "نسخه نافذ", "تاریخ نفوذ", "بازنگری بعدی", "دارای نسخه امضاشده");
        List<List<String>> rows = items.stream().map(d -> List.of(
                nvl(d.code()), nvl(d.documentType()), nvl(d.title()), nvl(d.ownerUnitName()),
                nvl(d.effectiveRevisionLabel()), fmtDate(d.effectiveFrom()), fmtDate(d.nextReviewDate()),
                d.hasEffectiveSignedFile() ? "بله" : "خیر"
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("اسناد مصوب IMS", headers, rows);
    }

    public byte[] exportAuditProgrammes(int principalId, String q) {
        List<ImsAuditService.ProgrammeDTO> items = auditService.listProgrammes(principalId).stream()
                .filter(p -> ImsPagination.matches(q, p.code(), p.title(), p.auditType(), p.status(), p.ownerUnitName()))
                .toList();
        List<String> headers = List.of("کد برنامه", "عنوان", "نوع ممیزی", "سال شمسی", "واحد متولی", "تعداد جلسات", "وضعیت");
        List<List<String>> rows = items.stream().map(p -> List.of(
                nvl(p.code()), nvl(p.title()),
                "INTERNAL".equalsIgnoreCase(p.auditType()) ? "داخلی" : "خارجی",
                String.valueOf(p.jalaliYear()),
                p.ownerUnitName() != null ? p.ownerUnitName() : "کل سازمان",
                String.valueOf(p.sessionCount()),
                nvl(p.status())
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("برنامه‌های ممیزی", headers, rows);
    }

    public byte[] exportCapaCases(int principalId, String q) {
        List<ImsCapaService.ActionCaseDTO> items = capaService.listVisible(principalId).stream()
                .filter(c -> ImsPagination.matches(q, c.code(), c.title(), c.caseType(), c.status(), c.ownerUnitName(), c.ownerName()))
                .toList();
        List<String> headers = List.of("کد پرونده", "عنوان", "نوع", "شدت", "اولویت", "واحد مالک", "مسئول پیگیری", "مهلت", "معوق", "وضعیت");
        List<List<String>> rows = items.stream().map(c -> List.of(
                nvl(c.code()), nvl(c.title()), nvl(c.caseType()), nvl(c.severity()), nvl(c.priority()),
                nvl(c.ownerUnitName()), nvl(c.ownerName()), fmtDate(c.dueDate()),
                c.overdue() ? "بله" : "خیر", nvl(c.status())
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("اقدامات اصلاحی CAPA", headers, rows);
    }

    public byte[] exportFormTemplates(int principalId, String q) {
        List<ImsFormTemplateService.TemplateDTO> templates = templateService.listTemplates(principalId).stream()
                .filter(t -> ImsPagination.matches(q, t.templateKey(), t.title(), t.documentType(), t.ownerUnitName()))
                .toList();
        List<ImsFormTemplateService.SubmissionSummary> submissions = templateService.listSubmissions(principalId);

        ExcelWorkbookBuilder wb = new ExcelWorkbookBuilder();
        wb.addSheet("قالب‌های فرم",
                List.of("کلید قالب", "عنوان", "نوع سند", "واحد مالک", "نسخه منتشرشده", "پوشه مقصد"),
                templates.stream().map(t -> List.of(
                        nvl(t.templateKey()), nvl(t.title()), nvl(t.documentType()), nvl(t.ownerUnitName()),
                        t.publishedVersionNumber() != null ? "v" + t.publishedVersionNumber() : "پیش‌نویس",
                        nvl(t.targetFolderLabel())
                )).toList());
        wb.addSheet("فرم‌های تکمیل‌شده",
                List.of("کد ثبت", "عنوان", "قالب", "نسخه قالب", "فایل تولیدی"),
                submissions.stream().map(s -> List.of(
                        nvl(s.submissionCode()), nvl(s.title()), nvl(s.templateTitle()),
                        "v" + s.templateVersionNumber(),
                        s.generatedFileRef() != null && s.generatedFileRef().accessible() ? nvl(s.generatedFileRef().fileName()) : "-"
                )).toList());
        return wb.toBytes();
    }

    public byte[] exportInbox(int principalId, String q) {
        List<ImsControlledDocumentService.PendingApprovalDTO> approvals = documentService.listPendingApprovalsForUser(principalId).stream()
                .filter(a -> ImsPagination.matches(q, a.documentCode(), a.documentTitle(), a.roleLabel(), a.revisionLabel()))
                .toList();
        List<WorkTaskDTO> tasks = workTaskService.listInbox(principalId).stream()
                .filter(t -> !"DOCUMENT_APPROVAL".equals(t.kind()))
                .filter(t -> ImsPagination.matches(q, t.title(), t.description(), t.kind(), t.status().name()))
                .toList();

        ExcelWorkbookBuilder wb = new ExcelWorkbookBuilder();
        wb.addSheet("تأیید اسناد منتظر",
                List.of("کد سند", "عنوان سند", "بازنگری", "دور بررسی", "مرحله", "قاعده مرحله", "سمت", "تاریخ ارجاع"),
                approvals.stream().map(a -> List.of(
                        nvl(a.documentCode()), nvl(a.documentTitle()), nvl(a.revisionLabel()),
                        String.valueOf(a.reviewCycle()), String.valueOf(a.stageNumber()),
                        "ANY".equalsIgnoreCase(a.stageRule()) ? "اولین تأیید" : "همه اعضا",
                        nvl(a.roleLabel()), fmtInstant(a.assignedAt())
                )).toList());
        wb.addSheet("وظایف کارتابل",
                List.of("عنوان وظیفه", "نوع", "اولویت", "وضعیت", "مجری", "صحه‌سنج", "مهلت فعلی", "معوق"),
                tasks.stream().map(t -> List.of(
                        nvl(t.title()), nvl(t.kind()),
                        t.priority() != null ? t.priority().name() : "",
                        t.status() != null ? t.status().name() : "",
                        nvl(t.assigneeName()), nvl(t.verifierName()),
                        fmtInstant(t.currentDueAt()), t.overdue() ? "بله" : "خیر"
                )).toList());
        return wb.toBytes();
    }

    public byte[] exportOrgUnits(String q) {
        List<OrgUnitService.OrgUnitDetailDTO> units = orgUnitService.listAllWithMembers().stream()
                .filter(u -> ImsPagination.matches(q, u.code(), u.name(), u.supervisorName()))
                .toList();
        List<String> headers = List.of("کد واحد", "نام واحد", "مسیر درختی", "سرپرست", "تعداد اعضا", "اعضای واحد", "وضعیت");
        List<List<String>> rows = units.stream().map(u -> List.of(
                nvl(u.code()), nvl(u.name()), nvl(u.path()), nvl(u.supervisorName()),
                String.valueOf(u.members().size()),
                u.members().stream().map(ImsIdentityPort.UserSummary::displayLabel).collect(Collectors.joining("، ")),
                u.active() ? "فعال" : "غیرفعال"
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("واحدهای سازمانی", headers, rows);
    }

    public byte[] exportStandards(String q) {
        var standards = standardService.listStandards();
        var editions = standardService.listEditions();
        var clauses = standardService.listClauses(null).stream()
                .filter(c -> ImsPagination.matches(q, c.code(), c.title(), c.description()))
                .toList();
        ExcelWorkbookBuilder wb = new ExcelWorkbookBuilder();
        wb.addSheet("استانداردها",
                List.of("کد استاندارد", "عنوان", "توضیحات", "وضعیت"),
                standards.stream().map(s -> List.of(
                        nvl(s.code()), nvl(s.title()), nvl(s.description()), s.active() ? "فعال" : "غیرفعال"
                )).toList());
        wb.addSheet("ویرایش‌ها",
                List.of("استاندارد", "کد ویرایش", "عنوان ویرایش", "وضعیت"),
                editions.stream().map(e -> List.of(
                        nvl(e.standardCode()), nvl(e.editionCode()), nvl(e.title()), e.active() ? "فعال" : "غیرفعال"
                )).toList());
        wb.addSheet("بندهای استاندارد",
                List.of("کد بند", "عنوان بند", "شرح بند", "وضعیت"),
                clauses.stream().map(c -> List.of(
                        nvl(c.code()), nvl(c.title()), nvl(c.description()), c.active() ? "فعال" : "غیرفعال"
                )).toList());
        return wb.toBytes();
    }

    public byte[] exportLookupsAndHolidays(String q) {
        var lookups = calendarService.listAllLookups().stream()
                .filter(l -> ImsPagination.matches(q, l.category(), l.stableKey(), l.labelFa(), l.labelEn()))
                .toList();
        var holidays = calendarService.listHolidays();
        ExcelWorkbookBuilder wb = new ExcelWorkbookBuilder();
        wb.addSheet("داده‌های پایه",
                List.of("دسته", "کلید پایدار", "عنوان فارسی", "عنوان انگلیسی"),
                lookups.stream().map(l -> List.of(
                        nvl(l.category()), nvl(l.stableKey()), nvl(l.labelFa()), nvl(l.labelEn())
                )).toList());
        wb.addSheet("تعطیلات رسمی",
                List.of("تاریخ شمسی", "تاریخ میلادی", "عنوان تعطیلی"),
                holidays.stream().map(h -> List.of(
                        fmtDate(h.holidayDate()),
                        h.holidayDate() != null ? h.holidayDate().toString() : "",
                        nvl(h.title())
                )).toList());
        return wb.toBytes();
    }

    private String fmtDate(LocalDate d) {
        return d == null ? "" : jalaliDate.format(d);
    }

    private String fmtInstant(Instant i) {
        return i == null ? "" : jalaliDate.format(i);
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }
}

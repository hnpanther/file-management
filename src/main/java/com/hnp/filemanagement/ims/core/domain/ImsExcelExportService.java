package com.hnp.filemanagement.ims.core.domain;

import com.hnp.filemanagement.ims.document.domain.ImsDocumentListService;
import com.hnp.filemanagement.ims.document.domain.ImsDocumentOrder;
import com.hnp.filemanagement.ims.core.web.ImsPagination;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.ims.document.domain.ImsFormTemplateService;
import com.hnp.filemanagement.ims.port.ImsIdentityPort;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.shared.util.JalaliDate;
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
    private final ImsDocumentListService documentLists;
    private final ImsFormTemplateService templateService;
    private final OrgUnitService orgUnitService;
    private final ImsIdentityPort identityPort;
    private final JalaliDate jalaliDate;

    public ImsExcelExportService(ImsControlledDocumentService documentService,
                                 ImsDocumentListService documentLists,
                                 ImsFormTemplateService templateService,
                                 OrgUnitService orgUnitService,
                                 ImsIdentityPort identityPort,
                                 JalaliDate jalaliDate) {
        this.documentService = documentService;
        this.documentLists = documentLists;
        this.templateService = templateService;
        this.orgUnitService = orgUnitService;
        this.identityPort = identityPort;
        this.jalaliDate = jalaliDate;
    }

    public byte[] exportControlledDocuments(int principalId, ImsDocumentListService.Filter filter,
                                            ImsDocumentOrder order) {
        List<ImsControlledDocumentService.ControlledDocumentDTO> items = documentLists.all(principalId, filter, order);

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

    public byte[] exportApprovedDocuments(int principalId, ImsDocumentListService.Filter filter, ImsDocumentOrder order) {
        List<ImsControlledDocumentService.ControlledDocumentDTO> items =
                documentLists.allApproved(principalId, filter, order);

        List<String> headers = List.of("کد یکتا", "نوع سند", "عنوان سند", "واحد مالک",
                "نسخه نافذ", "تاریخ نفوذ", "بازنگری بعدی", "دارای نسخه امضاشده");
        List<List<String>> rows = items.stream().map(d -> List.of(
                nvl(d.code()), nvl(d.documentType()), nvl(d.title()), nvl(d.ownerUnitName()),
                nvl(d.effectiveRevisionLabel()), fmtDate(d.effectiveFrom()), fmtDate(d.nextReviewDate()),
                d.hasEffectiveSignedFile() ? "بله" : "خیر"
        )).toList();
        return ExcelWorkbookBuilder.singleSheet("اسناد مصوب IMS", headers, rows);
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
        List<ImsControlledDocumentService.DocumentInboxItemDTO> tasks =
                documentService.listDocumentInboxItemsForUser(principalId).stream()
                        .filter(t -> ImsPagination.matches(q, t.documentCode(), t.documentTitle(), t.title(), t.description()))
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
                List.of("کد سند", "عنوان سند", "عنوان وظیفه", "شرح", "تاریخ"),
                tasks.stream().map(t -> List.of(
                        nvl(t.documentCode()), nvl(t.documentTitle()), nvl(t.title()), nvl(t.description()),
                        fmtInstant(t.createdAt())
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

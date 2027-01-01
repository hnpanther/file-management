package com.hnp.filemanagement.doccontrol.core.domain;

import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentListService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentOrder;
import com.hnp.filemanagement.doccontrol.core.web.DocControlPagination;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateService;
import com.hnp.filemanagement.doccontrol.port.DocControlIdentityPort;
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
public class DocControlExcelExportService {

    private final ControlledDocumentService documentService;
    private final ControlledDocumentListService documentLists;
    private final WordTemplateService templateService;
    private final OrgUnitService orgUnitService;
    private final DocControlIdentityPort identityPort;
    private final JalaliDate jalaliDate;

    public DocControlExcelExportService(ControlledDocumentService documentService,
                                 ControlledDocumentListService documentLists,
                                 WordTemplateService templateService,
                                 OrgUnitService orgUnitService,
                                 DocControlIdentityPort identityPort,
                                 JalaliDate jalaliDate) {
        this.documentService = documentService;
        this.documentLists = documentLists;
        this.templateService = templateService;
        this.orgUnitService = orgUnitService;
        this.identityPort = identityPort;
        this.jalaliDate = jalaliDate;
    }

    public byte[] exportControlledDocuments(int principalId, ControlledDocumentListService.Filter filter,
                                            ControlledDocumentOrder order) {
        List<ControlledDocumentService.ControlledDocumentDTO> items = documentLists.all(principalId, filter, order);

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

    public byte[] exportApprovedDocuments(int principalId, ControlledDocumentListService.Filter filter, ControlledDocumentOrder order) {
        List<ControlledDocumentService.ControlledDocumentDTO> items =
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
        List<WordTemplateService.TemplateDTO> templates = templateService.listTemplates(principalId).stream()
                .filter(t -> DocControlPagination.matches(q, t.templateKey(), t.title(), t.documentType(), t.ownerUnitName()))
                .toList();
        List<WordTemplateService.SubmissionSummary> submissions = templateService.listSubmissions(principalId);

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
        List<ControlledDocumentService.PendingApprovalDTO> approvals = documentService.listPendingApprovalsForUser(principalId).stream()
                .filter(a -> DocControlPagination.matches(q, a.documentCode(), a.documentTitle(), a.roleLabel(), a.revisionLabel()))
                .toList();
        List<ControlledDocumentService.DocumentInboxItemDTO> tasks =
                documentService.listDocumentInboxItemsForUser(principalId).stream()
                        .filter(t -> DocControlPagination.matches(q, t.documentCode(), t.documentTitle(), t.title(), t.description()))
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
                .filter(u -> DocControlPagination.matches(q, u.code(), u.name(), u.supervisorName()))
                .toList();
        List<String> headers = List.of("کد واحد", "نام واحد", "مسیر درختی", "سرپرست", "تعداد اعضا", "اعضای واحد", "وضعیت");
        List<List<String>> rows = units.stream().map(u -> List.of(
                nvl(u.code()), nvl(u.name()), nvl(u.path()), nvl(u.supervisorName()),
                String.valueOf(u.members().size()),
                u.members().stream().map(DocControlIdentityPort.UserSummary::displayLabel).collect(Collectors.joining("، ")),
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

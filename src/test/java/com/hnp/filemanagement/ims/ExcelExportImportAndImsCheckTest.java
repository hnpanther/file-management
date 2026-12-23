package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.ims.port.ImsContent;
import com.hnp.filemanagement.folder.domain.UserHomeService;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.domain.UserExcelService;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.ims.core.domain.ImsConfidentiality;
import com.hnp.filemanagement.ims.core.domain.OrgUnitService;
import com.hnp.filemanagement.ims.document.domain.DocxTemplateEngine;
import com.hnp.filemanagement.ims.document.domain.ImsControlledDocumentService;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.util.ExcelWorkbookBuilder;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests covering:
 * <ol>
 *   <li>Author-to-IMS draft handoff ({@code DRAFT → PENDING_IMS_CHECK → DRAFT} return or {@code IN_REVIEW}).</li>
 *   <li>RTL Excel ({@code .xlsx}) exports across all IMS and core DMS list endpoints.</li>
 *   <li>Excel user import (sample template, local/AD auth types, enabled/disabled, profile folder toggle,
 *       Persian digits, and per-row error reporting).</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ExcelExportImportAndImsCheckTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private AppSettingService appSettingService;
    @Autowired private OrgUnitService orgUnitService;
    @Autowired private ImsControlledDocumentService documentService;
    @Autowired private DocxTemplateEngine docxTemplateEngine;
    @Autowired private NotificationService notificationService;
    @Autowired private UserExcelService userExcelService;
    @Autowired private UserHomeService userHomeService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;

    private User admin;
    private User imsManager;
    private User author;
    private String suffix;

    @BeforeEach
    void setUp() {
        suffix = String.valueOf(TestData.nextSequence());
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));
        roleRepository.findByRoleNameIgnoreCase("USER")
                .orElseGet(() -> roleRepository.save(TestData.role("USER")));

        Permission managePerm = permissionRepository.findByPermissionName(PermissionEnum.IMS_DOCUMENT_MANAGE)
                .orElseGet(() -> permissionRepository.save(TestData.permission(PermissionEnum.IMS_DOCUMENT_MANAGE)));
        Permission submitDraftPerm = permissionRepository.findByPermissionName(PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT)
                .orElseGet(() -> permissionRepository.save(TestData.permission(PermissionEnum.IMS_DOCUMENT_SUBMIT_DRAFT)));
        Role imsMgrRole = TestData.role("IMS_MGR_" + suffix);
        imsMgrRole.getPermissions().add(managePerm);
        imsMgrRole = roleRepository.save(imsMgrRole);

        Role userRole = roleRepository.findByRoleNameIgnoreCase("USER").orElseThrow();
        userRole.getPermissions().add(submitDraftPerm);
        userRole = roleRepository.save(userRole);

        admin = saveUser("xladm_" + suffix, adminRole);
        imsManager = saveUser("xlmgr_" + suffix, imsMgrRole);
        author = saveUser("xlauth_" + suffix, userRole);
    }

    @Test
    @DisplayName("Author submits DRAFT to PENDING_IMS_CHECK, IMS manager can return to DRAFT or launch IN_REVIEW")
    void draftToPendingImsCheckReturnAndStartReview() {
        appSettingService.createAndSelectImsRootFolder("IMS_CHK_" + suffix, admin.getId());
        OrgUnitService.OrgUnitDTO unit = orgUnitService.create("CHK" + suffix, "واحد بررسی_" + suffix, null, admin.getId());
        orgUnitService.assignUserToUnit(author.getId(), unit.id(), admin.getId());

        byte[] docx = docxTemplateEngine.createSimpleRtlDocx("پیش‌نویس اولیه", "محتوا", Map.of(), null, null);
        ImsControlledDocumentService.ControlledDocumentDTO doc = documentService.createWithUpload(
                "PR", null, "سند درخواست کدگذاری", unit.id(),
                "request.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE, ImsContent.of(docx), 12,
                ImsConfidentiality.ORDINARY, author.getId());
        ImsControlledDocumentService.RevisionDTO rev = documentService.listRevisions(doc.externalId(), author.getId()).getFirst();
        assertThat(rev.status()).isEqualTo("DRAFT");

        // 1. Author decides draft is ready and sends it to PENDING_IMS_CHECK
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "نسخه نهایی آماده بررسی است", author.getId());
        assertThat(documentService.listRevisions(doc.externalId(), imsManager.getId()).getFirst().status())
                .isEqualTo("PENDING_IMS_CHECK");

        // IMS Manager receives a notification!
        assertThat(notificationService.listForUser(imsManager.getId(), false, 10))
                .anyMatch(n -> n.title().contains(doc.code()));

        // While PENDING_IMS_CHECK, regular author cannot edit the draft anymore
        assertThatThrownBy(() -> documentService.updateDraftRevisionWithUpload(
                doc.externalId(), rev.externalId(), "تغییر غیرمجاز", null, null, null, "تغییر", author.getId()))
                .isInstanceOf(AccessDeniedException.class);

        // 2. IMS Manager returns it back to author (DRAFT) for corrections
        documentService.returnRevisionToDraft(doc.externalId(), rev.externalId(), "فصل ۳ کامل‌تر شود", imsManager.getId());
        ImsControlledDocumentService.RevisionDTO returnedRev =
                documentService.listRevisions(doc.externalId(), author.getId()).getFirst();
        assertThat(returnedRev.status()).isEqualTo("DRAFT");
        assertThat(returnedRev.returnedReason()).contains("فصل ۳ کامل‌تر شود");

        // 3. Author edits again in DRAFT and re-sends to PENDING_IMS_CHECK
        documentService.updateDraftRevisionWithUpload(doc.externalId(), rev.externalId(), null,
                null, null, null, "فصل ۳ تکمیل شد", author.getId());
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "اصلاح شد", author.getId());
        assertThat(documentService.listRevisions(doc.externalId(), imsManager.getId()).getFirst().status())
                .isEqualTo("PENDING_IMS_CHECK");

        // 4. IMS Manager starts multi-stage review directly from PENDING_IMS_CHECK -> IN_REVIEW
        documentService.submitRevisionForReview(doc.externalId(), rev.externalId(), "SEQUENTIAL",
                List.of(new ImsControlledDocumentService.ApproverSpec(admin.getId(), "تصویب نهایی", 1, "ALL")),
                imsManager.getId());
        assertThat(documentService.listRevisions(doc.externalId(), imsManager.getId()).getFirst().status())
                .isEqualTo("IN_REVIEW");
    }

    @Test
    @DisplayName("All IMS and core DMS list Excel (.xlsx) export endpoints return valid RTL workbooks")
    void excelExportsReturnValidWorkbooksAcrossAllLists() throws Exception {
        appSettingService.createAndSelectImsRootFolder("IMS_XLS_" + suffix, admin.getId());
        OrgUnitService.OrgUnitDTO unit = orgUnitService.create("XLS" + suffix, "واحد اکسل_" + suffix, null, admin.getId());
        documentService.createWithUpload("WI", null, "سند آزمایشی اکسل", unit.id(),
                "sample.docx", DocxTemplateEngine.DOCX_CONTENT_TYPE,
                ImsContent.of(docxTemplateEngine.createSimpleRtlDocx("اکسل", "متن", Map.of(), null, null)),
                12, ImsConfidentiality.ORDINARY, admin.getId());

        List<String> exportUrls = List.of(
                "/ims/documents/export.xlsx",
                "/ims/approved-documents/export.xlsx",
                "/ims/audits/export.xlsx",
                "/ims/capa/export.xlsx",
                "/ims/templates/export.xlsx",
                "/ims/inbox/export.xlsx",
                "/ims/settings/org-units/export.xlsx",
                "/ims/settings/standards/export.xlsx",
                "/ims/settings/lookups/export.xlsx",
                "/users/export.xlsx",
                "/roles/export.xlsx",
                "/files/file-info/export.xlsx",
                "/files/history/export.xlsx",
                "/files/downloads/export.xlsx"
        );

        for (String url : exportUrls) {
            byte[] bytes = mockMvc.perform(get(url)
                            .with(user(principal(admin, PermissionEnum.ADMIN))))
                    .andExpect(status().isOk())
                    .andExpect(header().string("Content-Type", ExcelWorkbookBuilder.XLSX_CONTENT_TYPE))
                    .andReturn()
                    .getResponse()
                    .getContentAsByteArray();

            try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
                assertThat(wb.getNumberOfSheets()).as("sheets in %s", url).isGreaterThanOrEqualTo(1);
                assertThat(wb.getSheetAt(0).isRightToLeft()).as("RTL sheet in %s", url).isTrue();
            }
        }
    }

    @Test
    @DisplayName("Excel user import template downloads cleanly and bulk import creates local/AD users with enabled & profile-folder flags")
    void excelUserImportTemplateAndBulkImport() throws Exception {
        // 1. Download template
        byte[] templateBytes = mockMvc.perform(get("/users/import/template.xlsx")
                        .with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook tpl = new XSSFWorkbook(new ByteArrayInputStream(templateBytes))) {
            assertThat(tpl.getNumberOfSheets()).isEqualTo(2);
            assertThat(tpl.getSheetAt(0).getRow(0).getCell(0).getStringCellValue()).isEqualTo("کد پرسنلی");
        }

        // 2. Build a real .xlsx with 3 rows:
        //    Row 2: Local active user WITH personal profile folder (using Persian digits!)
        //    Row 3: Active Directory-only disabled user WITHOUT personal profile folder and empty password
        //    Row 4: Invalid row (short national code) -> reported as error without stopping rows 2 & 3!
        int seq = TestData.nextSequence();
        int p1 = 5000 + (seq % 4000);
        int p2 = p1 + 1;
        int p3 = p1 + 2;
        String u1 = "imp_local_" + seq;
        String u2 = "imp_ad_" + seq;
        String u3 = "imp_bad_" + seq;

        byte[] importXlsx = ExcelWorkbookBuilder.singleSheet("کاربران",
                List.of("کد پرسنلی", "نام", "نام خانوادگی", "شماره تلفن", "کد ملی",
                        "نام کاربری", "رمز عبور", "نوع احراز هویت", "وضعیت", "ایجاد پوشه پروفایل", "ایمیل"),
                List.of(
                        List.of(toPersianDigits(String.valueOf(p1)), "امیر", "حسینی",
                                "۰۹۱۲" + String.format("%07d", seq % 10_000_000),
                                String.format("%010d", 10000000 + seq),
                                u1, "StrongPass#2026!", "داخلی", "فعال", "بله", u1 + "@corp.local"),
                        List.of(String.valueOf(p2), "نگار", "شریفی",
                                "913" + String.format("%07d", seq % 10_000_000), // leading 0 stripped by Excel!
                                String.format("%010d", 20000000 + seq),
                                u2, "", "اکتیو دایرکتوری", "غیرفعال", "خیر", ""),
                        List.of(String.valueOf(p3), "ناقص", "کاربر",
                                "09141112233", "123", // invalid national code
                                u3, "StrongPass#2026!", "داخلی", "فعال", "بله", "")
                ));

        UserExcelService.ImportResult result = userExcelService.importUsers(new ByteArrayInputStream(importXlsx), admin.getId());
        assertThat(result.createdCount()).isEqualTo(2);
        assertThat(result.failedCount()).isEqualTo(1);
        assertThat(result.errors()).hasSize(1);
        assertThat(result.errors().getFirst().rowNumber()).isEqualTo(4);

        User createdLocal = userRepository.findByUsernameIgnoreCase(u1).orElseThrow();
        assertThat(createdLocal.getPersonelCode()).isEqualTo(p1);
        assertThat(createdLocal.getLoginType()).isEqualTo(1);
        assertThat(createdLocal.getEnabled()).isEqualTo(1);
        assertThat(createdLocal.getPhoneNumber()).startsWith("0912").hasSize(11);
        assertThat(userHomeService.homeOf(createdLocal.getId())).isPresent();

        User createdAd = userRepository.findByUsernameIgnoreCase(u2).orElseThrow();
        assertThat(createdAd.getLoginType()).isEqualTo(2);
        assertThat(createdAd.getEnabled()).isEqualTo(0);
        assertThat(createdAd.getPhoneNumber()).startsWith("0913").hasSize(11);
        assertThat(userHomeService.homeOf(createdAd.getId())).isEmpty();

        // 3. Also verify POST /users/import HTTP endpoint rejects unauthorized users and accepts SAVE_NEW_USER
        MockMultipartFile emptyFile = new MockMultipartFile("excelFile", "empty.xlsx",
                ExcelWorkbookBuilder.XLSX_CONTENT_TYPE, new byte[0]);
        mockMvc.perform(multipart("/users/import").file(emptyFile)
                        .with(csrf())
                        .with(user(principal(author, FixedRole.USER_PERMISSIONS.toArray(PermissionEnum[]::new)))))
                .andExpect(status().isForbidden());

        mockMvc.perform(multipart("/users/import").file(emptyFile)
                        .with(csrf())
                        .with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/users"));
    }

    private User saveUser(String username, Role role) {
        User u = TestData.user();
        u.setUsername(username);
        u.setEnabled(1);
        u.setState(0);
        if (role != null) {
            u.getRoles().add(role);
        }
        return userRepository.save(u);
    }

    private static String toPersianDigits(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            sb.append(c >= '0' && c <= '9' ? (char) ('\u06F0' + (c - '0')) : c);
        }
        return sb.toString();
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

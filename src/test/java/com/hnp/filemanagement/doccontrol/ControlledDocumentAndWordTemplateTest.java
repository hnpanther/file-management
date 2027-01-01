package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.doccontrol.port.DocControlContent;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.wordtemplate.domain.WordTemplateService;
import com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * End-to-end tests for ISO 9001 §7.5 Controlled Documents (atomic single-EFFECTIVE publishing) and
 * Versioned Form Builder + Word ({@code .docx}) Template fill stored directly into DMS.
 */
@SpringBootTest
@Transactional
class ControlledDocumentAndWordTemplateTest extends DatabaseSupport {

    @Autowired private ControlledDocumentService controlledDocumentService;
    @Autowired private WordTemplateService formTemplateService;
    @Autowired private OrgUnitService orgUnitService;
    @Autowired private DocControlDocumentPort documentPort;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private FolderRepository folderRepository;
    @Autowired private TagGroupRepository tagGroupRepository;

    private User admin;
    @Autowired private com.hnp.filemanagement.settings.domain.AppSettingService settings;
    private Folder targetFolder;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));
        admin = TestData.user();
        admin.setUsername("docadmin" + TestData.nextSequence());
        admin.getRoles().add(adminRole);
        admin = userRepository.save(admin);

        Folder sub = FolderFixture.chain(folderRepository, tagGroupRepository, admin).subCategory();
        targetFolder = FolderFixture.tag(folderRepository, sub, admin, "imsdocs" + TestData.nextSequence());
    }

    @Test
    @DisplayName("controlled document enforces system-wide unique code and atomically supersedes prior EFFECTIVE revision")
    void controlledDocumentLifecycle() {
        settings.createAndSelectDocControlRootFolder("IMS_" + TestData.nextSequence(), admin.getId());
        OrgUnitService.OrgUnitDTO unit = orgUnitService.create("DOC" + TestData.nextSequence(), "مدیریت اسناد", null, admin.getId());
        var doc = controlledDocumentService.create("PR", null, "روش اجرایی کنترل اسناد",
                unit.id(), targetFolder.getId(), null, null, 12, Confidentiality.ORDINARY, admin.getId());

        assertThat(doc.code()).startsWith("PR-" + unit.code() + "-");

        // Duplicate code system-wide is rejected
        assertThatThrownBy(() -> controlledDocumentService.create("PR", doc.code(), "تکراری",
                unit.id(), targetFolder.getId(), null, null, 12, Confidentiality.ORDINARY, admin.getId()))
                .isInstanceOf(DuplicateResourceException.class);

        // Rev-01 -> send to IMS check -> submit -> approve -> publish (EFFECTIVE)
        var rev1 = controlledDocumentService.addRevision(doc.externalId(), null, "ویرایش اول", admin.getId());
        controlledDocumentService.sendDraftToImsCheck(doc.externalId(), rev1.externalId(), "ارسال برای بررسی", admin.getId());
        controlledDocumentService.submitRevisionForReview(doc.externalId(), rev1.externalId(), admin.getId());
        controlledDocumentService.approveRevision(doc.externalId(), rev1.externalId(), "تأیید شد", admin.getId());
        var rev2 = controlledDocumentService.addRevision(doc.externalId(), null, "بازنگری دوم", admin.getId());
        assertThat(rev2.status()).isEqualTo("DRAFT");
        assertThatThrownBy(() -> controlledDocumentService.sendDraftToImsCheck(
                doc.externalId(), rev2.externalId(), null, admin.getId())).isInstanceOf(
                com.hnp.filemanagement.shared.exception.InvalidDataException.class);
        controlledDocumentService.publishRevision(doc.externalId(), rev1.externalId(), LocalDate.of(2026, 12, 18), admin.getId());

        assertThat(controlledDocumentService.getByExternalId(doc.externalId(), admin.getId()).effectiveRevisionLabel())
                .isEqualTo("Rev-01");

        // Rev-02 published -> atomically supersedes Rev-01
        controlledDocumentService.approveRevision(doc.externalId(), rev2.externalId(), "تأیید", admin.getId());
        controlledDocumentService.publishRevision(doc.externalId(), rev2.externalId(), LocalDate.of(2026, 12, 20), admin.getId());

        var revisions = controlledDocumentService.listRevisions(doc.externalId(), admin.getId());
        assertThat(revisions).hasSize(2);
        assertThat(revisions.get(0).revisionLabel()).isEqualTo("Rev-02");
        assertThat(revisions.get(0).status()).isEqualTo("EFFECTIVE");
        assertThat(revisions.get(1).revisionLabel()).isEqualTo("Rev-01");
        assertThat(revisions.get(1).status()).isEqualTo("SUPERSEDED");
    }

    @Test
    @DisplayName("versioned form + Word .docx template fills Persian values and repeating rows and stores output in DMS")
    void wordTemplateFormSubmissionEndToEnd() throws Exception {
        settings.createAndSelectDocControlRootFolder("DC_" + TestData.nextSequence(), admin.getId());
        settings.createAndSelectWordTemplateRootFolder("WT_" + TestData.nextSequence(), admin.getId());
        String schema = """
                {
                  "fields": [
                    {"key": "meeting_topic", "label": "موضوع جلسه", "type": "text", "required": true},
                    {"key": "meeting_date", "label": "تاریخ جلسه", "type": "jalali_date", "required": true},
                    {"key": "attendee_count", "label": "تعداد حاضرین", "type": "number", "required": true},
                    {"key": "decisions", "label": "مصوبات", "type": "repeating_group", "required": true, "columns": [
                      {"key": "item", "label": "ردیف", "type": "text", "required": true},
                      {"key": "action", "label": "شرح مصوبه", "type": "text", "required": true}
                    ]}
                  ]
                }
                """;
        var tpl = formTemplateService.createTemplate("FR_MIN_" + TestData.nextSequence(),
                "فرم صورتجلسه کمیته کیفیت", "تولید خودکار صورتجلسه Word", "FR",
                targetFolder.getId(), null, schema, admin.getId());

        assertThat(tpl.targetFolderId()).isEqualTo(targetFolder.getId());
        var v1 = formTemplateService.listVersions(tpl.externalId(), admin.getId()).get(0);
        // Generate starter .docx and upload it back as the version's custom Word template
        byte[] starterDocx = formTemplateService.generateStarterDocx(v1.externalId(), admin.getId());
        var v1WithDocx = formTemplateService.attachWordTemplate(
                v1.externalId(), "minutes-template.docx", DocControlContent.of(starterDocx), targetFolder.getId(), admin.getId());
        assertThat(v1WithDocx.detectedPlaceholders()).contains("meeting_topic", "meeting_date", "attendee_count");
        assertThat(v1WithDocx.detectedGroups().get("decisions")).containsExactlyInAnyOrder("item", "action");

        formTemplateService.publishVersion(v1.externalId(), admin.getId());

        // Editing schema after publishing creates v2 DRAFT without touching immutable v1
        var v2 = formTemplateService.saveVersionSchema(tpl.externalId(), schema, admin.getId());
        assertThat(v2.versionNumber()).isEqualTo(2);
        assertThat(v2.status()).isEqualTo("DRAFT");

        // Missing required field or invalid number is rejected server-side
        assertThatThrownBy(() -> formTemplateService.submitForm(tpl.externalId(), "جلسه ناقص",
                Map.of("meeting_topic", "", "meeting_date", "1405/09/27", "attendee_count", "5"),
                Map.of("decisions", List.of(Map.of("item", "1", "action", "تست"))),
                targetFolder.getId(), null, admin.getId()))
                .isInstanceOf(InvalidDataException.class);

        // Create a controlled document to receive the generated revision
        var cdoc = controlledDocumentService.create("FR", null, "آرشیو صورتجلسات",
                null, targetFolder.getId(), null, null, 12, Confidentiality.ORDINARY, admin.getId());

        // Valid submission fills the .docx template, stores it in DMS, and attaches it to cdoc!
        var submission = formTemplateService.submitForm(
                tpl.externalId(),
                "صورتجلسه بازنگری مدیریت آذر ۱۴۰۵",
                Map.of(
                        "meeting_topic", "بازنگری عملکرد فرایندها",
                        "meeting_date", "۱۴۰۵/۰۹/۲۷",
                        "attendee_count", "8"),
                Map.of("decisions", List.of(
                        Map.of("item", "۱", "action", "به‌روزرسانی شاخص‌های تولید"),
                        Map.of("item", "۲", "action", "برگزاری دوره آموزش ایزو"))),
                targetFolder.getId(),
                cdoc.id(),
                admin.getId());

        assertThat(submission.status()).isEqualTo("GENERATED");
        assertThat(submission.generatedFileRef()).isNotNull();
        assertThat(submission.generatedFileRef().accessible()).isTrue();
        assertThat(submission.generatedFileRef().fileName()).endsWith(".docx");

        assertThat(formTemplateService.listSubmissions(admin.getId()))
                .anyMatch(row -> row.submissionCode().equals(submission.submissionCode())
                        && row.templateVersionNumber() == 1 && row.generatedFileRef().accessible());
        User other = userRepository.saveAndFlush(TestData.user());
        assertThat(formTemplateService.listSubmissions(other.getId())).isEmpty();

        // Read back the actual generated .docx bytes from DMS storage and verify substituted Persian content!
        byte[] storedBytes = documentPort.readControlledRevision(submission.generatedFileRef().fileDetailsId(), admin.getId(), 25 * 1024 * 1024);
        String documentXml = extractDocumentXml(storedBytes);
        assertThat(documentXml)
                .contains(submission.submissionCode())
                .contains("بازنگری عملکرد فرایندها")
                .contains("۱۴۰۵/۰۹/۲۷")
                .contains("به‌روزرسانی شاخص‌های تولید")
                .contains("برگزاری دوره آموزش ایزو")
                .doesNotContain("{{meeting_topic}}");

        // Controlled document automatically received a DRAFT revision linked to the generated Word file!
        assertThat(controlledDocumentService.listRevisions(cdoc.externalId(), admin.getId())).hasSize(1);
    }

    private static String extractDocumentXml(byte[] docx) throws Exception {
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(docx))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("word/document.xml".equals(entry.getName())) {
                    return new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        throw new AssertionError("word/document.xml missing in generated docx");
    }
}

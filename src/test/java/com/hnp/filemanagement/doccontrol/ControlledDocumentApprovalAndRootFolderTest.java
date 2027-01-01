package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.file.domain.FileDetailsDTO;
import com.hnp.filemanagement.file.domain.FileInfoDTO;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.FolderTreeDeleteService;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.wordtemplate.domain.DocxTemplateEngine;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.doccontrol.document.domain.UserSignatureService;
import com.hnp.filemanagement.doccontrol.port.DocControlDocumentPort;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import com.hnp.filemanagement.trash.TrashPurgeGuard;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end tests for:
 * <ul>
 *   <li>Dedicated top-level IMS root folder setting ({@code Home/IMS}) and deletion protection.</li>
 *   <li>Multi-approver controlled document review cycle ({@code DRAFT → IN_REVIEW → APPROVED → EFFECTIVE}),
 *       approver return feedback, IMS coordinator return to {@code DRAFT} & re-submission, mid-cycle
 *       approver replacement (employee departure) and removal.</li>
 *   <li>User PNG/JPEG electronic signature upload and Apache POI {@code .docx} signature stamping
 *       while preserving the original unsigned revision and protecting the signed file from purge.</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ControlledDocumentApprovalAndRootFolderTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private AppSettingService appSettingService;
    @Autowired private FolderTreeDeleteService folderTreeDeleteService;
    @Autowired private FolderRepository folderRepository;
    @Autowired private FileService fileService;
    @Autowired private OrgUnitService orgUnitService;
    @Autowired private ControlledDocumentService documentService;
    @Autowired private UserSignatureService signatureService;
    @Autowired private DocxTemplateEngine docxTemplateEngine;
    @Autowired private DocControlDocumentPort documentPort;
    @Autowired private List<TrashPurgeGuard> purgeGuards;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;

    private User admin;
    private User approverA;
    private User approverB;
    private User approverC;
    private User approverD;
    private String suffix;

    @BeforeEach
    void setUp() {
        suffix = String.valueOf(TestData.nextSequence());
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));

        admin = createUser("imsadm_" + suffix, adminRole);
        approverA = createUser("imsa_" + suffix, null);
        approverB = createUser("imsb_" + suffix, null);
        approverC = createUser("imsc_" + suffix, null);
        approverD = createUser("imsd_" + suffix, null);
    }

    @Test
    @DisplayName("Dedicated IMS root folder under Home is selectable, protected against deletion, and auto-creates IMS subfolders")
    void dedicatedImsRootFolderLifecycleAndProtection() throws Exception {
        int docControlRootId = appSettingService.createAndSelectDocControlRootFolder("IMS_" + suffix, admin.getId());
        assertThat(appSettingService.getDocControlRootFolderId()).contains(docControlRootId);

        // Cannot delete the designated IMS root folder while configured
        assertThatThrownBy(() -> folderTreeDeleteService.deleteEmpty(docControlRootId, admin.getId()))
                .isInstanceOf(DependencyResourceException.class);
        assertThatThrownBy(() -> folderTreeDeleteService.deleteTree(docControlRootId, admin.getId()))
                .isInstanceOf(DependencyResourceException.class);

        // Auto-creating Controlled-Documents subfolder under IMS root works cleanly
        Integer subId = documentPort.ensureDocControlSubfolder("Controlled-Documents", admin.getId()).orElseThrow();
        assertThat(folderRepository.findById(subId).orElseThrow().getParent().getId()).isEqualTo(docControlRootId);

        // A nested subfolder (depth 2) cannot be selected as the IMS root folder
        assertThatThrownBy(() -> appSettingService.setDocControlRootFolderId(subId, admin.getId()))
                .isInstanceOf(InvalidDataException.class);

        // General settings page renders the IMS folder selector
        mockMvc.perform(get("/settings/general")
                        .with(user(principal(admin, PermissionEnum.GENERAL_SETTINGS_PAGE, PermissionEnum.SAVE_GENERAL_SETTINGS)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"docControlRootFolderId\"")))
                .andExpect(content().string(containsString("IMS_" + suffix)));
    }

    @Test
    @DisplayName("Full multi-approver review cycle with return to DRAFT, mid-cycle replace/remove, and Apache POI signature stamping")
    void multiApproverWorkflowReturnReplaceRemoveAndSignedWord() throws Exception {
        int docControlRootId = appSettingService.createAndSelectDocControlRootFolder("IMS_WF_" + suffix, admin.getId());
        OrgUnitService.OrgUnitDTO mntUnit = orgUnitService.create("MNT" + suffix, "نگهداری و تعمیرات", null, admin.getId());

        // 1. Author uploads unsigned draft Word (.docx)
        byte[] draftV1 = docxTemplateEngine.createSimpleRtlDocx(
                "دستورالعمل اجرای تعمیرات کمپرسور", "نسخه پیش‌نویس ۱", Map.of("واحد", "نت"), null, null);
        FileDetailsDTO uploadedV1 = uploadDocx(docControlRootId, "compressor-wi-" + suffix + ".docx", draftV1);

        // Create controlled document without explicit folderId -> automatically assigned to Home/IMS/Controlled-Documents
        ControlledDocumentService.ControlledDocumentDTO doc = documentService.create(
                "WI", null, "دستورالعمل اجرای تعمیرات کمپرسور",
                mntUnit.id(), null, uploadedV1.getFileInfoId(), uploadedV1.getId(), 12,
                Confidentiality.ORDINARY, admin.getId());
        assertThat(doc.code()).startsWith("WI-MNT" + suffix);

        ControlledDocumentService.RevisionDTO rev = documentService.listRevisions(doc.externalId(), admin.getId()).getFirst();
        assertThat(rev.status()).isEqualTo("DRAFT");
        assertThat(rev.reviewCycle()).isEqualTo(1);

        // 2. Author sends DRAFT to IMS check, then IMS Coordinator submits Rev-01 to IN_REVIEW with 3 approvers
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "آماده بررسی", admin.getId());
        documentService.submitRevisionForReview(doc.externalId(), rev.externalId(), List.of(
                new ControlledDocumentService.ApproverSpec(approverA.getId(), "تأیید فنی"),
                new ControlledDocumentService.ApproverSpec(approverB.getId(), "بررسی تضمین کیفیت"),
                new ControlledDocumentService.ApproverSpec(approverC.getId(), "تصویب نهایی")
        ), admin.getId());

        assertThat(documentService.listPendingApprovalsForUser(approverA.getId())).hasSize(1);
        assertThat(documentService.listPendingApprovalsForUser(approverB.getId())).hasSize(1);

        List<ControlledDocumentService.ApprovalStepDTO> cycle1Steps =
                documentService.listRevisions(doc.externalId(), admin.getId()).getFirst().approvalSteps();
        assertThat(cycle1Steps).hasSize(3);

        // Unauthorized user cannot decide approverA's step
        ControlledDocumentService.ApprovalStepDTO stepA1 = cycle1Steps.get(0);
        assertThatThrownBy(() -> documentService.decideApprovalStep(
                doc.externalId(), rev.externalId(), stepA1.externalId(), true, "hijack", approverB.getId()))
                .isInstanceOf(AccessDeniedException.class);

        // 3. Approver A returns document with feedback -> revision stays IN_REVIEW with returned flag
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), stepA1.externalId(),
                false, "فشار مجاز کمپرسور در بند ۴ اصلاح شود", approverA.getId());
        ControlledDocumentService.RevisionDTO afterReturn =
                documentService.listRevisions(doc.externalId(), admin.getId()).getFirst();
        assertThat(afterReturn.status()).isEqualTo("IN_REVIEW");
        assertThat(afterReturn.hasReturnedSteps()).isTrue();
        assertThat(afterReturn.returnedReason()).contains("فشار مجاز کمپرسور");

        // 4. IMS Coordinator returns IN_REVIEW -> DRAFT for editing
        documentService.returnRevisionToDraft(doc.externalId(), rev.externalId(),
                "برگشت جهت اصلاح بند ۴ طبق نظر فنی", admin.getId());
        assertThat(documentService.listRevisions(doc.externalId(), admin.getId()).getFirst().status()).isEqualTo("DRAFT");

        // Author uploads edited unsigned draft v2 and updates the DRAFT revision
        byte[] draftV2 = docxTemplateEngine.createSimpleRtlDocx(
                "دستورالعمل اجرای تعمیرات کمپرسور (ویرایش اصلاح‌شده)", "بند ۴ اصلاح شد", Map.of("فشار مجاز", "۸ بار"), null, null);
        FileDetailsDTO uploadedV2 = uploadDocx(docControlRootId, "compressor-wi-v2-" + suffix + ".docx", draftV2);
        documentService.updateDraftRevision(doc.externalId(), rev.externalId(), uploadedV2.getId(),
                "اصلاح فشار مجاز کمپرسور در بند ۴", admin.getId());

        // 5. Author sends edited DRAFT to IMS check, then IMS Coordinator re-submits -> reviewCycle becomes 2
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "نسخه اصلاح‌شده آماده است", admin.getId());
        documentService.submitRevisionForReview(doc.externalId(), rev.externalId(), List.of(
                new ControlledDocumentService.ApproverSpec(approverA.getId(), "تأیید فنی"),
                new ControlledDocumentService.ApproverSpec(approverB.getId(), "بررسی تضمین کیفیت"),
                new ControlledDocumentService.ApproverSpec(approverC.getId(), "تصویب نهایی")
        ), admin.getId());
        ControlledDocumentService.RevisionDTO cycle2Rev =
                documentService.listRevisions(doc.externalId(), admin.getId()).getFirst();
        assertThat(cycle2Rev.reviewCycle()).isEqualTo(2);

        List<ControlledDocumentService.ApprovalStepDTO> cycle2Steps = cycle2Rev.approvalSteps().stream()
                .filter(st -> st.reviewCycle() == 2).toList();
        assertThat(cycle2Steps).hasSize(3);

        // 6. Approver B leaves the company -> IMS Coordinator replaces Approver B with Approver D mid-cycle!
        ControlledDocumentService.ApprovalStepDTO stepB = cycle2Steps.get(1);
        ControlledDocumentService.ApprovalStepDTO stepD = documentService.replaceApproverStep(
                doc.externalId(), rev.externalId(), stepB.externalId(),
                approverD.getId(), "خروج کاربر قبلی از سازمان", admin.getId());
        assertThat(stepD.approverUserId()).isEqualTo(approverD.getId());
        assertThat(documentService.listPendingApprovalsForUser(approverB.getId())).isEmpty();
        assertThat(documentService.listPendingApprovalsForUser(approverD.getId())).hasSize(1);

        // 7. IMS Coordinator removes Approver C mid-cycle
        ControlledDocumentService.ApprovalStepDTO stepC = cycle2Steps.get(2);
        documentService.removeApproverStep(doc.externalId(), rev.externalId(), stepC.externalId(),
                "عدم نیاز به امضای مرحله ۳", admin.getId());

        // 8. Non-admin cannot upload signatures (admin-only policy); admin uploads valid PNG (invalid bytes rejected!)
        assertThatThrownBy(() -> signatureService.saveSignature(
                approverA.getId(), "مدیر فنی", createSampleSignaturePng(), approverA.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> signatureService.saveSignature(
                approverA.getId(), "مدیر فنی", "not-an-image".getBytes(StandardCharsets.UTF_8), admin.getId()))
                .isInstanceOf(InvalidDataException.class);
        byte[] pngSig = createSampleSignaturePng();
        signatureService.saveSignature(approverA.getId(), "مدیر نگهداری و تعمیرات", pngSig, admin.getId());

        // 9. Approver A approves, then Approver D approves -> revision auto-advances to APPROVED!
        ControlledDocumentService.ApprovalStepDTO stepA2 = cycle2Steps.get(0);
        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), stepA2.externalId(),
                true, "بند ۴ بررسی و تأیید شد", approverA.getId());
        assertThat(documentService.listRevisions(doc.externalId(), admin.getId()).getFirst().status()).isEqualTo("IN_REVIEW");

        documentService.decideApprovalStep(doc.externalId(), rev.externalId(), stepD.externalId(),
                true, "تأیید تضمین کیفیت", approverD.getId());
        assertThat(documentService.listRevisions(doc.externalId(), admin.getId()).getFirst().status()).isEqualTo("APPROVED");

        // 10. Publish EFFECTIVE with automatic Word signature stamping!
        documentService.publishRevision(doc.externalId(), rev.externalId(), null, true, admin.getId());

        ControlledDocumentService.RevisionDTO published =
                documentService.listRevisions(doc.externalId(), admin.getId()).getFirst();
        assertThat(published.status()).isEqualTo("EFFECTIVE");
        assertThat(published.signedFileRef()).isNotNull();
        assertThat(published.signedFileRef().accessible()).isTrue();
        assertThat(published.signedFileRef().fileName()).endsWith("-signed.docx");

        // 11. Inspect the signed Word (.docx) with Apache POI: original text intact, approval table added, PNG embedded!
        byte[] signedBytes = documentPort.readControlledRevision(published.signedFileRef().fileDetailsId(), admin.getId(), 25 * 1024 * 1024);
        try (XWPFDocument signedDoc = new XWPFDocument(new ByteArrayInputStream(signedBytes))) {
            assertThat(signedDoc.getAllPictures()).hasSize(1); // approverA's real PNG signature embedded!
            String fullText = signedDoc.getParagraphs().stream().map(p -> p.getText()).reduce("", (a, b) -> a + "\n" + b)
                    + signedDoc.getTables().stream().map(t -> t.getText()).reduce("", (a, b) -> a + "\n" + b);
            assertThat(fullText)
                    .contains("دستورالعمل اجرای تعمیرات کمپرسور")
                    .contains("جدول بررسی، تصویب و امضای سند کنترل‌شده")
                    .contains("مدیر نگهداری و تعمیرات")
                    .contains("بند ۴ بررسی و تأیید شد")
                    .contains("تأیید تضمین کیفیت")
                    .contains("تأیید الکترونیکی"); // approverD fallback electronic stamp
        }

        // Original unsigned draft still has ZERO embedded pictures!
        byte[] origBytes = documentPort.readControlledRevision(uploadedV2.getId(), admin.getId(), 25 * 1024 * 1024);
        try (XWPFDocument origDoc = new XWPFDocument(new ByteArrayInputStream(origBytes))) {
            assertThat(origDoc.getAllPictures()).isEmpty();
        }

        // 12. Signed file & revision are protected from Recycle Bin purge by DocControlTrashPurgeGuard
        int signedFileInfoId = published.signedFileRef().fileInfoId();
        int signedFileDetailsId = published.signedFileRef().fileDetailsId();
        assertThat(purgeGuards.stream().anyMatch(g -> g.reasonFileCannotBePurged(signedFileInfoId).isPresent())).isTrue();
        assertThat(purgeGuards.stream().anyMatch(g -> g.reasonRevisionCannotBePurged(signedFileDetailsId).isPresent())).isTrue();

        // 13. Web views & signature image endpoint render cleanly
        mockMvc.perform(get("/document-control/documents/{ext}", doc.externalId())
                        .with(user(principal(admin, PermissionEnum.DOC_CONTROL_DOCUMENT_PAGE, PermissionEnum.ADMIN)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("-signed.docx")))
                .andExpect(content().string(containsString("خروج کاربر قبلی از سازمان")));

        mockMvc.perform(get("/document-control/signatures/{uid}/image", approverA.getId())
                        .with(user(principal(approverA, PermissionEnum.DOC_CONTROL_INBOX_PAGE))))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_PNG));
    }

    private FileDetailsDTO uploadDocx(int folderId, String fileName, byte[] bytes) {
        FileInfoDTO dto = new FileInfoDTO();
        dto.setFolderId(folderId);
        dto.setDescription("unsigned controlled doc draft");
        dto.setMultipartFile(new MockMultipartFile("multipartFile", fileName,
                DocxTemplateEngine.DOCX_CONTENT_TYPE, bytes));
        return fileService.createNewFileManaged(dto, admin.getId(), FileService.PRIVATE);
    }

    private User createUser(String username, Role role) {
        User u = TestData.user();
        u.setUsername(username);
        u.setEnabled(1);
        u.setState(0);
        if (role != null) {
            u.getRoles().add(role);
        }
        return userRepository.save(u);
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

    private static byte[] createSampleSignaturePng() throws Exception {
        BufferedImage img = new BufferedImage(120, 48, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(15, 23, 42));
        g.drawLine(10, 34, 108, 14);
        g.dispose();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ImageIO.write(img, "png", baos);
        return baos.toByteArray();
    }
}

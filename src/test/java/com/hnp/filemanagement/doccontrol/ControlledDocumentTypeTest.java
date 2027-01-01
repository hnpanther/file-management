package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.doccontrol.core.domain.Confidentiality;
import com.hnp.filemanagement.doccontrol.core.domain.OrgUnitService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentService;
import com.hnp.filemanagement.doccontrol.document.domain.ControlledDocumentTypeService;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.settings.domain.AppSettingService;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies roadmap 8.26 step 2: configurable document types, prefix immutability once in use,
 * deactivation instead of deletion, and pre-populating default approval routes on first cycle.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ControlledDocumentTypeTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private ControlledDocumentTypeService documentTypeService;
    @Autowired private ControlledDocumentService documentService;
    @Autowired private OrgUnitService orgUnitService;
    @Autowired private AppSettingService appSettingService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private EntityManager entityManager;

    private User admin;
    private User approverA;
    private User approverB;
    private OrgUnitService.OrgUnitDTO unit;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> roleRepository.save(TestData.role(FixedRole.ADMIN.roleName())));
        admin = TestData.user();
        admin.setUsername("dtadmin" + TestData.nextSequence());
        admin.setRoles(Set.of(adminRole));
        admin = userRepository.save(admin);

        approverA = TestData.user();
        approverA.setUsername("dtappa" + TestData.nextSequence());
        approverA.setFirstName("علی");
        approverA.setLastName("رضایی");
        approverA = userRepository.save(approverA);

        approverB = TestData.user();
        approverB.setUsername("dtappb" + TestData.nextSequence());
        approverB.setFirstName("مریم");
        approverB.setLastName("کریمی");
        approverB = userRepository.save(approverB);

        int seq = TestData.nextSequence();
        appSettingService.createAndSelectDocControlRootFolder("DC_TYPES_" + seq, admin.getId());
        unit = orgUnitService.create("UTP" + seq, "واحد حقوقی", null, admin.getId());
        entityManager.flush();
    }

    @Test
    @DisplayName("Seeded default document types are present and custom types support numbering, default routes, prefix lock, and deactivation")
    void customDocumentTypeLifecycleAndDefaultRoute() throws Exception {
        assertThat(documentTypeService.listActive())
                .extracting(ControlledDocumentTypeService.DocumentTypeDTO::codePrefix)
                .contains("PR", "WI", "BL", "FR", "PL", "ST");

        // Create a custom document type (CN = Contract) with a 2-stage default approval route
        String prefix = "CN" + (TestData.nextSequence() % 900 + 100);
        var created = documentTypeService.create(
                prefix, "قرارداد", 24, "SEQUENTIAL",
                List.of(
                        new ControlledDocumentTypeService.RouteStepSpec(1, "ALL", "بررسی حقوقی", approverA.getId()),
                        new ControlledDocumentTypeService.RouteStepSpec(2, "ALL", "تصویب مدیرعامل", approverB.getId())),
                admin.getId());

        assertThat(created.codePrefix()).isEqualTo(prefix);
        assertThat(created.reviewPeriodMonths()).isEqualTo(24);
        assertThat(created.defaultRoute()).hasSize(2);

        // Registering a document of the custom type uses its prefix and default review cycle
        var doc = documentService.create(prefix, null, "قرارداد تأمین تجهیزات", unit.id(),
                null, null, null, 0, Confidentiality.ORDINARY, admin.getId());
        assertThat(doc.code()).startsWith(prefix + "-" + unit.code() + "-");
        assertThat(doc.reviewCycleMonths()).isEqualTo(24);

        // Move revision to PENDING_CONTROL_CHECK -> document detail pre-populates default approval route
        var rev = documentService.addRevision(doc.externalId(), null, "پیش‌نویس قرارداد", admin.getId());
        documentService.sendDraftToImsCheck(doc.externalId(), rev.externalId(), "ارسال", admin.getId());

        entityManager.flush();
        entityManager.clear();

        mockMvc.perform(get("/document-control/documents/" + doc.externalId())
                        .with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("قرارداد")))
                .andExpect(content().string(containsString("data-prior-stage=\"1\"")))
                .andExpect(content().string(containsString("data-prior-stage=\"2\"")))
                .andExpect(content().string(containsString("بررسی حقوقی")))
                .andExpect(content().string(containsString("تصویب مدیرعامل")));

        // Prefix cannot be renamed once documents use this type
        assertThatThrownBy(() -> documentTypeService.update(
                created.id(), "NEWP", "قرارداد", 24, "SEQUENTIAL", List.of(), admin.getId()))
                .isInstanceOfSatisfying(InvalidDataException.class,
                        e -> assertThat(e.getMessageCode()).contains("docControl.docTypes.error.prefixLocked"));

        // Deleting an in-use type is refused; deactivating succeeds and blocks new documents
        assertThatThrownBy(() -> documentTypeService.delete(created.id(), admin.getId()))
                .isInstanceOf(DependencyResourceException.class);

        documentTypeService.setActive(created.id(), false, admin.getId());
        assertThatThrownBy(() -> documentService.create(prefix, null, "قرارداد جدید", unit.id(),
                null, null, null, 12, Confidentiality.ORDINARY, admin.getId()))
                .isInstanceOfSatisfying(InvalidDataException.class,
                        e -> assertThat(e.getMessageCode()).contains("docControl.docTypes.error.invalidOrInactive"));

        // Existing document remains readable after type deactivation
        assertThat(documentService.getByExternalId(doc.externalId(), admin.getId()).documentType()).isEqualTo(prefix);
    }

    @Test
    @DisplayName("Unused document type can be deleted and unauthorized users are forbidden from managing document types")
    void unusedTypeDeletionAndAuthorization() throws Exception {
        User plain = userRepository.save(TestData.user());
        mockMvc.perform(get("/document-control/settings/document-types")
                        .with(user(principal(plain, PermissionEnum.DOC_CONTROL_DASHBOARD_PAGE))))
                .andExpect(status().isForbidden());

        String prefix = "MN" + (TestData.nextSequence() % 900 + 100);
        mockMvc.perform(post("/document-control/settings/document-types")
                        .with(user(principal(admin, PermissionEnum.ADMIN)))
                        .with(csrf())
                        .param("codePrefix", prefix)
                        .param("title", "صورت‌جلسه")
                        .param("reviewPeriodMonths", "6")
                        .param("defaultApprovalMode", "PARALLEL"))
                .andExpect(status().is3xxRedirection());

        var created = documentTypeService.findByCodePrefix(prefix).orElseThrow();
        documentTypeService.delete(created.getId(), admin.getId());
        assertThat(documentTypeService.findByCodePrefix(prefix)).isEmpty();
    }

    private static UserDetailsImpl principal(User u, PermissionEnum... perms) {
        UserDetailsImpl p = new UserDetailsImpl();
        p.setId(u.getId());
        p.setUsername(u.getUsername());
        p.setPassword("x");
        p.setEnabled(1);
        p.setState(0);
        p.setLoginType(0);
        p.setPermissions(List.of(perms));
        return p;
    }
}

package com.hnp.filemanagement.report.access;

import com.hnp.filemanagement.file.domain.FileDetails;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.file.domain.FileShareLink;
import com.hnp.filemanagement.file.persistence.FileDetailsRepository;
import com.hnp.filemanagement.file.persistence.FileInfoRepository;
import com.hnp.filemanagement.file.persistence.FileShareLinkRepository;
import com.hnp.filemanagement.folder.domain.ApiKeyFolderGrant;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccess;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderClass;
import com.hnp.filemanagement.folder.domain.FolderPermission;
import com.hnp.filemanagement.folder.domain.RoleClassGrant;
import com.hnp.filemanagement.folder.domain.RoleFolderGrant;
import com.hnp.filemanagement.folder.domain.UserFolderGrant;
import com.hnp.filemanagement.folder.persistence.FolderClassRepository;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.folder.persistence.RoleClassGrantRepository;
import com.hnp.filemanagement.folder.persistence.TagGroupRepository;
import com.hnp.filemanagement.identity.domain.ApiKey;
import com.hnp.filemanagement.identity.domain.ApiKeyKind;
import com.hnp.filemanagement.identity.domain.FixedRole;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.ApiKeyRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.report.access.domain.AccessReportDTOs.*;
import com.hnp.filemanagement.report.access.domain.AccessReportService;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.FolderFixture;
import com.hnp.filemanagement.support.TestData;
import jakarta.persistence.EntityManager;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Integration tests for Roadmap 13.7 Access Report ({@code /settings/access}):
 * five audit questions, exact agreement with {@link FolderAccessService}, security findings,
 * ISO 27001 periodic review sign-off, privacy-safe Excel export, and RBAC enforcement.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {"filemanagement.folder-access.enabled=true"})
class AccessReportTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private AccessReportService accessReportService;
    @Autowired
    private FolderAccessService folderAccessService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private FolderRepository folderRepository;
    @Autowired
    private TagGroupRepository tagGroupRepository;
    @Autowired
    private FolderClassRepository folderClassRepository;
    @Autowired
    private RoleClassGrantRepository roleClassGrantRepository;
    @Autowired
    private ApiKeyRepository apiKeyRepository;
    @Autowired
    private FileInfoRepository fileInfoRepository;
    @Autowired
    private FileDetailsRepository fileDetailsRepository;
    @Autowired
    private FileShareLinkRepository fileShareLinkRepository;
    @Autowired
    private EntityManager entityManager;

    private User admin;
    private User directUser;
    private User roleUser;
    private User classUser;
    private User outsider;
    private User disabledWithGrant;
    private Role folderRole;
    private Role classRole;
    private Role emptyRole;
    private ApiKey apiKey;
    private FolderFixture.Chain chain;
    private Folder deepFolder;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName())
                .orElseGet(() -> {
                    Role r = new Role();
                    r.setRoleName(FixedRole.ADMIN.roleName());
                    return roleRepository.save(r);
                });

        admin = TestData.user();
        admin.setRoles(Set.of(adminRole));
        userRepository.save(admin);

        chain = FolderFixture.chain(folderRepository, tagGroupRepository, admin);

        FolderClass invoiceClass = new FolderClass();
        invoiceClass.setName("invoice-class-" + TestData.nextSequence());
        invoiceClass.setTitle("InvoiceClass-" + TestData.nextSequence());
        invoiceClass.setCreatedBy(admin);
        folderClassRepository.save(invoiceClass);

        deepFolder = FolderFixture.tag(folderRepository, chain.subCategory(), admin, "Invoices-" + TestData.nextSequence());
        deepFolder.setFolderClass(invoiceClass);
        folderRepository.saveAndFlush(deepFolder);
        folderRepository.rewriteClassPaths(deepFolder.getPath(), "/" + invoiceClass.getId() + "/", 1);

        folderRole = new Role();
        folderRole.setRoleName("FINANCE_ROLE_" + TestData.nextSequence());
        folderRole.getFolderGrants().add(new RoleFolderGrant(folderRole, chain.subCategory(), FolderPermission.READ));
        roleRepository.save(folderRole);

        classRole = new Role();
        classRole.setRoleName("INVOICE_CLASS_ROLE_" + TestData.nextSequence());
        roleRepository.save(classRole);

        RoleClassGrant classGrant = new RoleClassGrant();
        classGrant.setRole(classRole);
        classGrant.setFolderClass(invoiceClass);
        classGrant.setScopeFolder(chain.category());
        classGrant.setPermission(FolderPermission.WRITE);
        roleClassGrantRepository.save(classGrant);

        emptyRole = new Role();
        emptyRole.setRoleName("UNUSED_ROLE_" + TestData.nextSequence());
        roleRepository.save(emptyRole);

        directUser = TestData.user();
        userRepository.save(directUser);
        entityManager.persist(new UserFolderGrant(directUser, deepFolder, FolderPermission.WRITE));

        roleUser = TestData.user();
        roleUser.setRoles(Set.of(folderRole));
        userRepository.save(roleUser);

        classUser = TestData.user();
        classUser.setRoles(Set.of(classRole));
        userRepository.save(classUser);

        outsider = TestData.user();
        userRepository.save(outsider);

        disabledWithGrant = TestData.user();
        disabledWithGrant.setEnabled(0);
        disabledWithGrant.setRoles(Set.of(folderRole));
        userRepository.save(disabledWithGrant);

        apiKey = new ApiKey();
        apiKey.setKeyId("key" + TestData.nextSequence());
        apiKey.setSecretHash("0".repeat(64));
        apiKey.setTitle("Integration Key " + TestData.nextSequence());
        apiKey.setEnabled(1);
        apiKey.setKind(ApiKeyKind.V1);
        apiKey.setCreatedBy(admin);
        apiKey.getFolderGrants().add(new ApiKeyFolderGrant(apiKey, chain.subCategory(), FolderPermission.READ));
        apiKeyRepository.save(apiKey);

        entityManager.flush();
        entityManager.clear();
    }

    @Test
    @DisplayName("Q1 whoReachesFolder agrees 100% with FolderAccessService across direct, role, class, ADMIN, and outsider")
    void whoReachesFolderAgreesWithFolderAccessService() {
        FolderAccessReport report = accessReportService.whoReachesFolder(deepFolder.getId(), 0, 100);

        List<User> allSubjects = List.of(admin, directUser, roleUser, classUser, outsider, disabledWithGrant);
        for (User u : allSubjects) {
            FolderAccess actual = folderAccessService.accessFor(u.getId());
            boolean canRead = actual.canRead(deepFolder.getPath());
            boolean canWrite = actual.canWrite(deepFolder.getPath());

            PersonFolderAccessRow reported = report.people().stream()
                    .filter(p -> p.userId() == u.getId())
                    .findFirst().orElse(null);

            if (!canRead) {
                assertThat(reported).as("outsider %s must not appear", u.getUsername()).isNull();
            } else {
                assertThat(reported).as("authorized user %s must appear", u.getUsername()).isNotNull();
                assertThat(reported.effectiveVerb()).isEqualTo(canWrite ? "WRITE" : "READ");
                assertThat(reported.reasons()).isNotEmpty();
            }
        }

        assertThat(report.apiKeys()).extracting(ApiKeyFolderAccessRow::apiKeyId).contains(apiKey.getId());
    }

    @Test
    @DisplayName("Q2, Q3, Q4, Q5 report grants, folder counts, public files, and live share links accurately")
    void allFiveQuestionsReturnCompleteReports() {
        FileInfo publicFile = TestData.fileInfo(admin, deepFolder, "public-doc-" + TestData.nextSequence());
        publicFile.setState(0); // public
        fileInfoRepository.save(publicFile);
        FileDetails rev = TestData.fileDetails(admin, publicFile, 1, "pdf");
        rev.setState(0);
        fileDetailsRepository.save(rev);

        FileShareLink link = new FileShareLink();
        link.setTokenHash(UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
        link.setFileDetails(rev);
        link.setExpiresAt(Instant.now().plus(7, ChronoUnit.DAYS));
        link.setDownloadCount(0);
        link.setFailedAttempts(0);
        link.setCreatedBy(admin);
        fileShareLinkRepository.save(link);
        entityManager.flush();

        PersonAccessReport personReport = accessReportService.whatPersonReaches(classUser.getId());
        assertThat(personReport.isAdmin()).isFalse();
        assertThat(personReport.grants()).anyMatch(g -> g.grantKind().equals("ROLE_CLASS") && g.coveredFolders() >= 1);

        RoleAccessReport roleReport = accessReportService.whatRoleGrants(folderRole.getId(), 0, 50);
        assertThat(roleReport.folderGrants()).hasSize(1);
        assertThat(roleReport.folderGrants().getFirst().coveredFolders()).isGreaterThanOrEqualTo(2);
        assertThat(roleReport.holders()).extracting(UserOption::id).contains(roleUser.getId(), disabledWithGrant.getId());

        ApiKeyAccessReport keyReport = accessReportService.whatApiKeyReaches(apiKey.getId());
        assertThat(keyReport.usable()).isTrue();
        assertThat(keyReport.folderGrants()).hasSize(1);
        assertThat(keyReport.folderGrants().getFirst().coveredFolders()).isGreaterThanOrEqualTo(2);

        OpenOutsideReport openReport = accessReportService.openOutsideFolderAccess(0, 0, 50);
        assertThat(openReport.totalPublicFiles()).isGreaterThanOrEqualTo(1);
        assertThat(openReport.totalLiveShareLinks()).isGreaterThanOrEqualTo(1);
        assertThat(openReport.liveShareLinks()).anyMatch(l -> l.linkId() == link.getId() && !l.hasPassword());
    }

    @Test
    @DisplayName("Findings tab flags disabled user with grants, unused key, unused role, and review sign-off clears unreviewed role")
    void findingsAndPeriodicReviewSignOff() throws Exception {
        FindingsReport before = accessReportService.findings(90, 90);
        assertThat(before.disabledWithGrants()).extracting(DisabledWithGrantsFinding::userId).contains(disabledWithGrant.getId());
        assertThat(before.apiKeyFindings()).extracting(ApiKeyFinding::apiKeyId).contains(apiKey.getId());
        assertThat(before.unusedRoles()).extracting(RoleOption::id).contains(emptyRole.getId());
        assertThat(before.unreviewedRoles()).extracting(UnreviewedSubjectFinding::subjectId).contains(folderRole.getId());

        mockMvc.perform(post("/settings/access/reviews")
                        .with(user(principalOf(admin, PermissionEnum.ACCESS_REPORT_REVIEW)))
                        .with(csrf())
                        .param("subjectKind", "ROLE")
                        .param("subjectId", String.valueOf(folderRole.getId()))
                        .param("note", "Quarterly ISO 27001 review completed")
                        .param("returnTab", "role"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/settings/access?tab=role&roleId=" + folderRole.getId()));

        FindingsReport after = accessReportService.findings(90, 90);
        assertThat(after.unreviewedRoles()).extracting(UnreviewedSubjectFinding::subjectId).doesNotContain(folderRole.getId());
    }

    @Test
    @DisplayName("Excel export contains username and full name and never leaks national code, phone number, or email")
    void excelExportProtectsPersonalData() throws Exception {
        MvcResult result = mockMvc.perform(get("/settings/access/export.xlsx")
                        .with(user(principalOf(admin, PermissionEnum.ACCESS_REPORT_PAGE)))
                        .param("tab", "folder")
                        .param("folderId", String.valueOf(deepFolder.getId())))
                .andExpect(status().isOk())
                .andReturn();

        byte[] bytes = result.getResponse().getContentAsByteArray();
        assertThat(bytes).isNotEmpty();

        StringBuilder allText = new StringBuilder();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            for (int s = 0; s < wb.getNumberOfSheets(); s++) {
                Sheet sheet = wb.getSheetAt(s);
                for (Row row : sheet) {
                    for (Cell cell : row) {
                        allText.append(cell.toString()).append(' ');
                    }
                }
            }
        }
        String text = allText.toString();
        assertThat(text).contains(directUser.getUsername());
        assertThat(text).doesNotContain(directUser.getNationalCode());
        assertThat(text).doesNotContain(directUser.getPhoneNumber());
        assertThat(text).doesNotContain(directUser.getEmail());
    }

    @Test
    @DisplayName("RBAC denies unauthorized users and renders all tabs for authorized readers")
    void rbacEnforcedOnAccessReportEndpoints() throws Exception {
        mockMvc.perform(get("/settings/access")
                        .with(user(principalOf(outsider))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/settings/access/reviews")
                        .with(user(principalOf(outsider, PermissionEnum.ACCESS_REPORT_PAGE)))
                        .with(csrf())
                        .param("subjectKind", "OVERALL"))
                .andExpect(status().isForbidden());

        UserDetailsImpl reader = principalOf(admin, PermissionEnum.ACCESS_REPORT_PAGE);
        mockMvc.perform(get("/settings/access").with(user(reader)).param("tab", "findings"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/settings/access").with(user(reader)).param("tab", "folder")
                        .param("folderId", String.valueOf(deepFolder.getId())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/settings/access").with(user(reader)).param("tab", "user")
                        .param("userId", String.valueOf(directUser.getId())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/settings/access").with(user(reader)).param("tab", "role")
                        .param("roleId", String.valueOf(folderRole.getId())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/settings/access").with(user(reader)).param("tab", "key")
                        .param("apiKeyId", String.valueOf(apiKey.getId())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/settings/access").with(user(reader)).param("tab", "open"))
                .andExpect(status().isOk());
    }

    private static UserDetailsImpl principalOf(User u, PermissionEnum... perms) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(u.getId());
        principal.setUsername(u.getUsername());
        principal.setPassword("irrelevant");
        principal.setEnabled(u.getEnabled());
        principal.setState(0);
        principal.setLoginType(u.getLoginType());
        principal.setPermissions(List.of(perms));
        return principal;
    }
}

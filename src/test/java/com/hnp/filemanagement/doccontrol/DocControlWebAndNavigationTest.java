package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web authorization & navigation tests for the IMS module and Notification Inbox.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class DocControlWebAndNavigationTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;

    private User admin;
    private User plainUser;

    @BeforeEach
    void setUp() {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));
        admin = TestData.user();
        admin.setUsername("webimsadmin" + TestData.nextSequence());
        admin.getRoles().add(adminRole);
        admin = userRepository.save(admin);

        plainUser = TestData.user();
        plainUser.setUsername("webimsplain" + TestData.nextSequence());
        plainUser = userRepository.save(plainUser);
    }

    @Test
    @DisplayName("all IMS pages render for authorized users, show dedicated IMS sidebar section, and deny unauthorized users")
    void imsRoutesAndSidebarAuthorization() throws Exception {
        UserDetailsImpl adminPrincipal = principal(admin, PermissionEnum.ADMIN);
        UserDetailsImpl plainPrincipal = principal(plainUser, PermissionEnum.FILE_INFO_PAGE);

        // Authorized user reaches every IMS workspace page and sees dedicated #nav-section-doc-control + notification bell
        for (String path : List.of("/document-control", "/document-control/inbox", "/document-control/documents", "/word-templates", "/document-control/settings/org-units",
                "/document-control/settings/document-types", "/notifications")) {
            mockMvc.perform(get(path).with(user(adminPrincipal)).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("id=\"nav-section-doc-control\"")))
                    .andExpect(content().string(containsString("id=\"nav-notifications-bell\"")));
        }

        // Plain user without IMS permissions receives 403 on all IMS endpoints
        for (String path : List.of("/document-control", "/document-control/inbox", "/document-control/documents", "/word-templates", "/document-control/settings/org-units",
                "/document-control/settings/document-types")) {
            mockMvc.perform(get(path).with(user(plainPrincipal)).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isForbidden());
        }

        // What the module no longer has is not there, for anybody.
        for (String path : List.of("/document-control/audits", "/document-control/capa", "/document-control/settings/standards", "/document-control/settings/lookups")) {
            mockMvc.perform(get(path).with(user(adminPrincipal)).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isNotFound());
        }

        // Plain user CAN access their own /notifications inbox and does NOT see #nav-section-doc-control
        mockMvc.perform(get("/notifications").with(user(plainPrincipal)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("id=\"nav-section-doc-control\""))));
    }

    private static UserDetailsImpl principal(User user, PermissionEnum... perms) {
        UserDetailsImpl d = new UserDetailsImpl();
        d.setId(user.getId());
        d.setUsername(user.getUsername());
        d.setPassword("x");
        d.setEnabled(1);
        d.setState(0);
        d.setLoginType(0);
        d.setPermissions(List.of(perms));
        return d;
    }
}

package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies that disabling {@code filemanagement.document-control.enabled=false} hides the IMS sidebar section
 * and returns 404 on every {@code /document-control/**} route (roadmap 8.13 #10, NFR-19).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = "filemanagement.document-control.enabled=false")
class DocControlDisabledToggleTest extends DatabaseSupport {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;

    @Test
    @DisplayName("IMS routes return 404 and sidebar hides IMS menu when filemanagement.document-control.enabled=false")
    void imsDisabledReturns404AndHidesMenu() throws Exception {
        Role adminRole = roleRepository.findByRoleNameIgnoreCase("ADMIN")
                .orElseGet(() -> roleRepository.save(TestData.role("ADMIN")));
        User admin = TestData.user();
        admin.setUsername("imsoff" + TestData.nextSequence());
        admin.getRoles().add(adminRole);
        admin = userRepository.save(admin);

        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(admin.getId());
        principal.setUsername(admin.getUsername());
        principal.setPassword("x");
        principal.setEnabled(1);
        principal.setState(0);
        principal.setLoginType(0);
        principal.setPermissions(List.of(PermissionEnum.ADMIN));

        mockMvc.perform(get("/document-control").with(user(principal)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/document-control/documents").with(user(principal)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/document-control/settings/document-types").with(user(principal)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isNotFound());

        // Standalone Word Templates remain available even when Document Control is disabled (roadmap 8.27).
        mockMvc.perform(get("/word-templates").with(user(principal)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"nav-word-templates\"")))
                .andExpect(content().string(not(containsString("id=\"nav-section-doc-control\""))));

        // Host pages still work identically without the Document Control sidebar section
        mockMvc.perform(get("/notifications").with(user(principal)).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"nav-word-templates\"")))
                .andExpect(content().string(not(containsString("id=\"nav-section-doc-control\""))));
    }
}

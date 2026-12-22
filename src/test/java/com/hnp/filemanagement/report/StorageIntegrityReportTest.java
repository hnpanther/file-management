package com.hnp.filemanagement.report;

import com.hnp.filemanagement.storage.StorageIntegrityService;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web surface of the periodic/manual SHA-256 integrity scrubber on {@code /reports/integrity}
 * (roadmap 13.2): permission enforcement, manual run trigger, report display, and CSV export.
 */
@SpringBootTest
@AutoConfigureMockMvc
class StorageIntegrityReportTest extends DatabaseSupport {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private StorageIntegrityService integrity;

    private User admin;
    private User viewerOnly;

    @BeforeEach
    void setUp() {
        // Do not commit an ADMIN role into the shared Testcontainers database; MockMvc supplies
        // the principal's authorities directly and folder access is off by default in tests.
        admin = userRepository.save(TestData.user());
        viewerOnly = userRepository.save(TestData.user());
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM storage_integrity_finding");
        jdbc.update("DELETE FROM storage_integrity_run");
    }

    @Test
    @DisplayName("only RUN_INTEGRITY_CHECK or ADMIN may trigger an integrity scan; report shows the run and exports CSV")
    void manualTriggerPermissionAndReportView() throws Exception {
        // Viewer with only REPORTS_PAGE does not see the run button and receives 403 on POST
        mockMvc.perform(get("/reports/integrity")
                        .with(user(principal(viewerOnly, PermissionEnum.REPORTS_PAGE)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("integrity-run-actions"))));

        mockMvc.perform(post("/reports/integrity/run")
                        .with(user(principal(viewerOnly, PermissionEnum.REPORTS_PAGE)))
                        .with(csrf()))
                .andExpect(status().isForbidden());

        // Admin sees the button and can trigger a full scan
        mockMvc.perform(get("/reports/integrity")
                        .with(user(principal(admin, PermissionEnum.ADMIN)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("integrity-run-actions")));

        mockMvc.perform(post("/reports/integrity/run")
                        .param("fullScan", "true")
                        .with(user(principal(admin, PermissionEnum.REPORTS_PAGE, PermissionEnum.RUN_INTEGRITY_CHECK)))
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/reports/integrity"))
                .andExpect(flash().attributeExists("integrityAlertMessage"));

        // After the scan, the integrity report renders the findings table and exports it as CSV
        mockMvc.perform(get("/reports/integrity")
                        .with(user(principal(admin, PermissionEnum.ADMIN)))
                        .accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("report-table-findings")));

        mockMvc.perform(get("/reports/integrity/csv")
                        .param("table", "findings")
                        .with(user(principal(admin, PermissionEnum.ADMIN))))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("a scan longer than the request's patience goes on by itself, and is recorded when it ends")
    void longScanOutlivesTheRequest() throws Exception {
        assertThat(integrity.startManual(admin.getId(), true, Duration.ZERO)).isEmpty();
        Integer finished = 0;
        for (int i = 0; i < 300 && finished == 0; i++) {
            Thread.sleep(100);
            finished = jdbc.queryForObject("SELECT count(*) FROM storage_integrity_run WHERE finished_at IS NOT NULL", Integer.class);
        }
        assertThat(finished).isEqualTo(1);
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

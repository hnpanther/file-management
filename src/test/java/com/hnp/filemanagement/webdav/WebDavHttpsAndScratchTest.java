package com.hnp.filemanagement.webdav;

import com.hnp.filemanagement.file.web.UploadTempDirectory;
import com.hnp.filemanagement.identity.domain.Permission;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies WebDAV HTTPS enforcement ({@code filemanagement.webdav.require-https=true}) and
 * {@link WebDavScratchStore} pattern matching, per-user isolation, and expired-file sweeping.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "filemanagement.webdav.enabled=true",
        "filemanagement.webdav.require-https=true"
})
class WebDavHttpsAndScratchTest extends DatabaseSupport {

    private static final String RAW_PASS = "HttpsPass#2026!";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PermissionRepository permissionRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("require-https=true rejects plain HTTP with 403 and accepts HTTPS or X-Forwarded-Proto: https")
    void requireHttpsEnforced() throws Exception {
        String suffix = String.valueOf(TestData.nextSequence());
        Role role = TestData.role("DAV_HTTPS_" + suffix);
        Permission p = permissionRepository.findByPermissionName(PermissionEnum.WEBDAV_ACCESS).orElseGet(() -> {
            Permission created = new Permission();
            created.setPermissionName(PermissionEnum.WEBDAV_ACCESS);
            created.setDescription("WEBDAV_ACCESS");
            return permissionRepository.save(created);
        });
        role.getPermissions().add(p);
        role = roleRepository.saveAndFlush(role);
        User user = TestData.user();
        user.setUsername("davhttps_" + suffix);
        user.setPassword(passwordEncoder.encode(RAW_PASS));
        user.setEnabled(1);
        user.setState(0);
        user.getRoles().add(role);
        userRepository.saveAndFlush(user);

        // Plain HTTP -> 403
        mockMvc.perform(options("/dav/")
                        .with(httpBasic(user.getUsername(), RAW_PASS)))
                .andExpect(status().isForbidden());

        // TLS terminated at reverse proxy (X-Forwarded-Proto: https) -> 200
        mockMvc.perform(options("/dav/")
                        .header("X-Forwarded-Proto", "https")
                        .with(httpBasic(user.getUsername(), RAW_PASS)))
                .andExpect(status().isOk());

        // Direct HTTPS (request.isSecure() == true) -> 207
        mockMvc.perform(request(HttpMethod.valueOf("PROPFIND"), "/dav/")
                        .header("Depth", "0")
                        .with(req -> {
                            req.setSecure(true);
                            return req;
                        })
                        .with(httpBasic(user.getUsername(), RAW_PASS)))
                .andExpect(status().is(207));
    }

    @Test
    @DisplayName("WebDavScratchStore classifies Office/OS temp names, isolates users, and sweeps expired files")
    void scratchStoreClassificationIsolationAndSweep(@TempDir Path tempDir) throws Exception {
        assertThat(WebDavScratchStore.isScratchName("~$Budget.xlsx")).isTrue();
        assertThat(WebDavScratchStore.isScratchName("~WRL0004.tmp")).isTrue();
        assertThat(WebDavScratchStore.isScratchName("draft.wbk")).isTrue();
        assertThat(WebDavScratchStore.isScratchName("._report.pdf")).isTrue();
        assertThat(WebDavScratchStore.isScratchName("Thumbs.db")).isTrue();
        assertThat(WebDavScratchStore.isScratchName(".DS_Store")).isTrue();
        assertThat(WebDavScratchStore.isScratchName("desktop.ini")).isTrue();
        assertThat(WebDavScratchStore.isScratchName("report.docx")).isFalse();
        assertThat(WebDavScratchStore.isScratchName("گزارش.pdf")).isFalse();

        Instant now = Instant.parse("2026-12-18T12:00:00Z");
        Clock fixedClock = Clock.fixed(now, ZoneOffset.UTC);
        WebDavProperties props = new WebDavProperties(true, true, 5000, 24, 3600);
        WebDavScratchStore store = new WebDavScratchStore(new UploadTempDirectory(tempDir.toString(), null), props, fixedClock);

        store.putBytes(101, 5, "~$doc.docx", "owner-alice".getBytes(StandardCharsets.UTF_8));
        assertThat(store.find(101, 5, "~$doc.docx")).isPresent();
        assertThat(store.find(202, 5, "~$doc.docx")).isEmpty(); // strict per-user isolation

        // Age the file past retention (25h ago) and sweep
        Path userDir = tempDir.resolve("webdav-scratch").resolve("u-101").resolve("f-5");
        try (var files = Files.list(userDir)) {
            for (Path p : files.toList()) {
                Files.setLastModifiedTime(p, FileTime.from(now.minus(Duration.ofHours(25))));
            }
        }
        store.sweepExpired();
        assertThat(store.find(101, 5, "~$doc.docx")).isEmpty();
    }
}

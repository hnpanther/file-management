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
import org.springframework.core.io.ByteArrayResource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.util.unit.DataSize;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
    @DisplayName("HTTPS enforcement trusts the servlet transport and rejects unverified forwarded headers")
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
        role.getPermissions().add(permissionRepository.findByPermissionName(PermissionEnum.FILE_EXPLORER_PAGE)
                .orElseGet(() -> {
                    Permission browse = new Permission();
                    browse.setPermissionName(PermissionEnum.FILE_EXPLORER_PAGE);
                    browse.setDescription("FILE_EXPLORER_PAGE");
                    return permissionRepository.save(browse);
                }));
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

        // An untrusted raw header alone must not grant access. Tomcat sets isSecure for trusted proxies.
        mockMvc.perform(options("/dav/")
                        .header("X-Forwarded-Proto", "https")
                        .with(httpBasic(user.getUsername(), RAW_PASS)))
                .andExpect(status().isForbidden());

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
        WebDavProperties props = new WebDavProperties(true, true, 5000, 24, 3600,
                DataSize.ofBytes(1000));
        WebDavScratchStore store = new WebDavScratchStore(new UploadTempDirectory(tempDir.toString(), null), props, fixedClock);

        put(store, 101, "~$doc.docx", "owner-alice".getBytes(StandardCharsets.UTF_8));
        assertThat(store.find(101, 5, "~$doc.docx")).isPresent();
        assertThat(store.find(202, 5, "~$doc.docx")).isEmpty(); // strict per-user isolation

        // A Persian name longer than a file name may be, once spelled out in hexadecimal.
        String longName = "گزارش".repeat(16) + ".tmp";
        put(store, 101, longName, new byte[]{1, 2, 3});
        assertThat(store.listForFolder(101, 5)).extracting(WebDavScratchStore.ScratchEntry::name).contains(longName);

        // One person's area has a limit; replacing a file counts its old bytes as free, and another's is untouched.
        put(store, 101, "~big.tmp", new byte[600]);
        put(store, 101, "~big.tmp", new byte[550]);
        assertThatThrownBy(() -> put(store, 101, "~more.tmp", new byte[400]))
                .isInstanceOf(WebDavScratchStore.ScratchQuotaExceeded.class);
        assertThat(store.find(101, 5, "~more.tmp")).isEmpty();
        put(store, 202, "~more.tmp", new byte[400]);

        // A lock ends when its time does.
        String token = store.lock(101, 5, "~$doc.docx", Duration.ofMinutes(5));
        assertThat(store.lock(101, 5, "~$doc.docx", Duration.ofMinutes(5))).isEqualTo(token);
        assertThat(store.unlock(101, 5, "~$doc.docx", "another")).isFalse();
        assertThat(store.unlock(101, 5, "~$doc.docx", token)).isTrue();
        store.lock(101, 5, "~$doc.docx", Duration.ZERO);
        assertThat(store.find(101, 5, "~$doc.docx").orElseThrow().lockToken()).isNull();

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

    private static void put(WebDavScratchStore store, int userId, String name, byte[] bytes) throws java.io.IOException {
        store.put(userId, 5, name, new ByteArrayResource(bytes), bytes.length);
    }
}

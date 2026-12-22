package com.hnp.filemanagement.webdav;

import com.hnp.filemanagement.folder.domain.UserHomeService;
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
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Opt in with -Ddav.windows=true. Uses the real WebClient against an isolated test server. */
@EnabledOnOs(OS.WINDOWS)
@EnabledIfSystemProperty(named = "dav.windows", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "filemanagement.webdav.enabled=true",
        "filemanagement.folder-access.enabled=true", "filemanagement.webdav.require-https=false"
})
class WebDavWindowsTest extends DatabaseSupport {

    @Autowired private UserHomeService homes;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PermissionRepository permissions;
    @Autowired private PasswordEncoder encoder;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    @DisplayName("Windows WebClient opens an empty dotted home, lists only that home and saves a text file")
    void windowsPersonalDrive(@Value("${local.server.port}") int port) throws Exception {
        Role role = TestData.role("WINDOWS_" + TestData.nextSequence());
        for (var permission : List.of(PermissionEnum.WEBDAV_ACCESS, PermissionEnum.FILE_EXPLORER_PAGE,
                PermissionEnum.REST_GET_FOLDER_CONTENT, PermissionEnum.DOWNLOAD_FILE, PermissionEnum.SAVE_NEW_FILE,
                PermissionEnum.SAVE_NEW_FILE_DETAILS, PermissionEnum.REST_CREATE_FOLDER, PermissionEnum.CHECK_OUT_FILE,
                PermissionEnum.REST_DELETE_FILE_INFO)) {
            role.getPermissions().add(permissions.findByPermissionName(permission).orElseGet(() -> {
                Permission p = new Permission();
                p.setPermissionName(permission);
                p.setDescription(permission.name());
                return permissions.save(p);
            }));
        }
        role = roles.saveAndFlush(role);
        String password = UUID.randomUUID().toString();
        User owner = account("test.member" + TestData.nextSequence(), password, role);
        account("test.other" + TestData.nextSequence(), UUID.randomUUID().toString(), role);
        String mount = "\\\\127.0.0.1@" + port + "\\DavWWWRoot\\dav";
        netUse(mount, password, "/user:" + owner.getUsername(), "/persistent:no");
        try {
            Path profiles = Path.of(mount).resolve(homes.profiles().getName());
            try (var visible = Files.list(profiles)) {
                assertThat(visible.map(path -> path.getFileName().toString()).toList()).containsExactly(owner.getUsername());
            }
            Path home = profiles.resolve(owner.getUsername());
            try (var contents = Files.list(home)) {
                assertThat(contents.toList()).isEmpty();
            }
            Path saved = home.resolve("sample.txt");
            Files.writeString(saved, "Test document");
            assertThat(Files.readString(saved)).isEqualTo("Test document");
            // Saved again over itself, as an editor does: one new version, and never an empty one in between.
            Files.writeString(saved, "Second text, a little longer");
            assertThat(Files.readString(saved)).isEqualTo("Second text, a little longer");
            assertThat(jdbc.queryForList("""
                    SELECT d.version || ':' || d.file_size FROM file_details d JOIN file_info f ON f.id = d.file_info_id
                    WHERE f.created_by = ? ORDER BY d.id""", String.class, owner.getId())).containsExactly("1:13", "2:28");
            Files.delete(saved);
        } finally {
            netUse(mount, "/delete", "/y");
        }
    }

    private User account(String name, String password, Role role) {
        User user = TestData.user();
        user.setUsername(name);
        user.setPassword(encoder.encode(password));
        user.setEnabled(1);
        user.setLoginType(0);
        user.setState(0);
        user.getRoles().add(role);
        user = users.saveAndFlush(user);
        homes.ensureHome(user.getId(), user.getId());
        return user;
    }

    private static void netUse(String... args) throws Exception {
        var command = new java.util.ArrayList<>(List.of("net.exe", "use"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        if (!process.waitFor(45, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Windows WebClient did not respond");
        }
        assertThat(process.exitValue()).as("net use: %s", new String(process.getInputStream().readAllBytes())).isZero();
    }
}

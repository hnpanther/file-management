package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.Role;
import com.hnp.filemanagement.identity.domain.RoleService;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A permission taken from a role is taken at once (issue 155): a session carries the authorities it signed in with,
 * so the holders' sessions end when the change commits - and only then, and only theirs. Not {@code @Transactional}:
 * what is tested happens after a commit, so the rows are its own and named so that no other test meets them.
 */
@SpringBootTest
class RolePermissionSessionsTest extends DatabaseSupport {

    @Autowired
    private RoleService roleService;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private PermissionRepository permissionRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserDetailsServiceImpl userDetailsService;
    @Autowired
    private TrackedSessionRegistry sessionRegistry;
    @Autowired
    private TransactionTemplate transactions;

    @Test
    @DisplayName("the holders are signed out when a permission is taken, not when one is given, and nobody else ever is")
    void takenAtOnce() {
        Role role = new Role();
        role.setRoleName("SESSIONS_" + TestData.nextSequence());
        User holder = TestData.user();
        User other = TestData.user();
        transactions.executeWithoutResult(status -> {
            for (PermissionEnum name : List.of(PermissionEnum.FILE_INFO_PAGE, PermissionEnum.DOWNLOAD_FILE)) {
                permissionRepository.findByPermissionName(name).orElseGet(() -> permissionRepository.save(TestData.permission(name)));
            }
            roleRepository.save(role);
            holder.getRoles().add(role);
            userRepository.saveAll(List.of(holder, other));
        });
        UserDetailsImpl theirs = (UserDetailsImpl) userDetailsService.loadUserByUsername(holder.getUsername());
        UserDetailsImpl somebodyElses = (UserDetailsImpl) userDetailsService.loadUserByUsername(other.getUsername());
        String session = "role-session-" + TestData.nextSequence();
        String otherSession = "role-session-" + TestData.nextSequence();
        sessionRegistry.registerNewSession(session, theirs);
        sessionRegistry.registerNewSession(otherSession, somebodyElses);
        try {
            roleService.updatePermissionsOfRole(role.getId(), ids(PermissionEnum.FILE_INFO_PAGE, PermissionEnum.DOWNLOAD_FILE), other.getId());
            assertThat(sessionRegistry.getSessionInformation(session).isExpired()).as("given: nobody is signed out").isFalse();

            transactions.executeWithoutResult(status -> {
                roleService.updatePermissionsOfRole(role.getId(), ids(PermissionEnum.FILE_INFO_PAGE), other.getId());
                status.setRollbackOnly();
            });
            assertThat(sessionRegistry.getSessionInformation(session).isExpired()).as("a change that did not commit").isFalse();

            roleService.updatePermissionsOfRole(role.getId(), ids(PermissionEnum.FILE_INFO_PAGE), other.getId());
            assertThat(sessionRegistry.getSessionInformation(session).isExpired()).as("taken").isTrue();
            assertThat(sessionRegistry.getSessionInformation(otherSession).isExpired()).as("not a holder").isFalse();
        } finally {
            sessionRegistry.removeSessionInformation(session);
            sessionRegistry.removeSessionInformation(otherSession);
        }
    }

    @Test
    @DisplayName("the scheduled jobs have more than one thread, so a long one holds up no other (issue 171)")
    void moreThanOneSchedulerThread() throws IOException {
        // The shipped file, not this context's: the tests have an application.properties of their own.
        Properties shipped = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources/application.properties"))) {
            shipped.load(reader);
        }
        String size = shipped.getProperty("spring.task.scheduling.pool.size");
        assertThat(size).startsWith("${FILEMANAGEMENT_SCHEDULER_THREADS:");
        assertThat(Integer.parseInt(size.replaceAll("\\D", ""))).isGreaterThan(1);
    }

    private List<Integer> ids(PermissionEnum... names) {
        return permissionRepository.findByPermissionNameIn(List.of(names)).stream().map(p -> p.getId()).toList();
    }
}

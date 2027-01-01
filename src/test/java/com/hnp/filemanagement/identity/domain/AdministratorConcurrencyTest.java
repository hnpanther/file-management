package com.hnp.filemanagement.identity.domain;

import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Concurrency tests for the last-enabled-administrator invariant (issue 192): two simultaneous
 * disables, two simultaneous demotions, one of each, or a caller being demoted while attempting
 * another admin change must serialise on the fixed {@code ADMIN} role row so the installation can
 * never be left without an enabled administrator.
 *
 * <p>Runs non-transactionally so real committed PostgreSQL transactions race. Does <b>not</b> leave
 * a committed {@code ADMIN} or {@code USER} role row behind in the shared test database — any role
 * or user created in {@link #setUp()} is removed unconditionally in {@link #tearDown()} so
 * subsequent {@code @Transactional} tests that create {@code ADMIN} themselves never collide on
 * {@code uq_role_role_name}.
 */
@SpringBootTest
class AdministratorConcurrencyTest extends DatabaseSupport {

    @Autowired
    private UserService userService;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;

    private int adminRoleId;
    private int userRoleId;
    private boolean createdAdminRole;
    private boolean createdUserRole;
    private final List<Integer> suspendedOtherAdmins = new ArrayList<>();
    private final List<Integer> createdUserIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        suspendedOtherAdmins.clear();
        createdUserIds.clear();
        createdAdminRole = false;
        createdUserRole = false;

        transactions.executeWithoutResult(status -> {
            Role existingAdmin = roleRepository.findByRoleNameIgnoreCase(FixedRole.ADMIN.roleName()).orElse(null);
            if (existingAdmin != null) {
                adminRoleId = existingAdmin.getId();
            } else {
                adminRoleId = roleRepository.save(TestData.role(FixedRole.ADMIN.roleName())).getId();
                createdAdminRole = true;
            }
            Role existingUser = roleRepository.findByRoleNameIgnoreCase(FixedRole.USER.roleName()).orElse(null);
            if (existingUser != null) {
                userRoleId = existingUser.getId();
            } else {
                userRoleId = roleRepository.save(TestData.role(FixedRole.USER.roleName())).getId();
                createdUserRole = true;
            }
        });

        List<Integer> existing = jdbc.queryForList("""
                SELECT u.id FROM app_user u
                JOIN user_role ur ON ur.user_id = u.id
                JOIN role r ON r.id = ur.role_id
                WHERE u.enabled = 1 AND upper(r.role_name) = 'ADMIN'
                """, Integer.class);
        suspendedOtherAdmins.addAll(existing);
        for (Integer id : suspendedOtherAdmins) {
            jdbc.update("UPDATE app_user SET enabled = 0 WHERE id = ?", id);
        }
    }

    @AfterEach
    void tearDown() {
        for (Integer id : createdUserIds) {
            jdbc.update("DELETE FROM action_history WHERE user_id = ? OR entity_id = ?", id, id);
            jdbc.update("DELETE FROM user_role WHERE user_id = ?", id);
            jdbc.update("DELETE FROM app_user WHERE id = ?", id);
        }
        if (createdAdminRole) {
            jdbc.update("DELETE FROM user_role WHERE role_id = ?", adminRoleId);
            jdbc.update("DELETE FROM role WHERE id = ?", adminRoleId);
        }
        if (createdUserRole) {
            jdbc.update("DELETE FROM user_role WHERE role_id = ?", userRoleId);
            jdbc.update("DELETE FROM role WHERE id = ?", userRoleId);
        }
        for (Integer id : suspendedOtherAdmins) {
            jdbc.update("UPDATE app_user SET enabled = 1 WHERE id = ?", id);
        }
    }

    @Test
    @DisplayName("two concurrent disables of the only two enabled admins keep at least one enabled")
    void twoConcurrentDisablesLeaveOneAdmin() throws Exception {
        int adminA = createAdmin();
        int adminB = createAdmin();

        Outcome outcome = race(
                () -> userService.changeEnabled(adminA, 0, adminB),
                () -> userService.changeEnabled(adminB, 0, adminA));

        assertThat(outcome.succeeded()).isEqualTo(1);
        assertThat(outcome.failures()).singleElement().isInstanceOf(InvalidDataException.class);
        assertThat(enabledAdminCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("two concurrent demotions of the only two enabled admins keep at least one enabled")
    void twoConcurrentDemotionsLeaveOneAdmin() throws Exception {
        int adminA = createAdmin();
        int adminB = createAdmin();

        Outcome outcome = race(
                () -> userService.updateUserRoles(adminA, List.of(userRoleId), adminB),
                () -> userService.updateUserRoles(adminB, List.of(userRoleId), adminA));

        assertThat(outcome.succeeded()).isEqualTo(1);
        assertThat(outcome.failures()).singleElement().isInstanceOf(InvalidDataException.class);
        assertThat(enabledAdminCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("a concurrent disable and demotion of the only two enabled admins keep at least one enabled")
    void concurrentDisableAndDemotionLeaveOneAdmin() throws Exception {
        int adminA = createAdmin();
        int adminB = createAdmin();

        Outcome outcome = race(
                () -> userService.changeEnabled(adminA, 0, adminB),
                () -> userService.updateUserRoles(adminB, List.of(userRoleId), adminA));

        assertThat(outcome.succeeded()).isEqualTo(1);
        assertThat(outcome.failures()).singleElement().isInstanceOf(InvalidDataException.class);
        assertThat(enabledAdminCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("an administrator demoted concurrently cannot demote another administrator right after")
    void demotedCallerIsRefusedOnSecondChange() throws Exception {
        int adminA = createAdmin();
        int adminB = createAdmin();
        int adminC = createAdmin();

        // Hold ADMIN lock in tx1 while demoting adminB; tx2 (called by adminB to demote adminC)
        // waits on the lock, then sees adminB is no longer ADMIN and is refused with user.adminOnly.
        CountDownLatch lockHeld = new CountDownLatch(1);
        CountDownLatch tx2Started = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> tx1 = CompletableFuture.runAsync(() -> transactions.executeWithoutResult(status -> {
                roleRepository.lockAdminRole();
                lockHeld.countDown();
                await(tx2Started);
                sleepQuietly(150);
                userService.updateUserRoles(adminB, List.of(userRoleId), adminA);
            }), pool);

            CompletableFuture<Throwable> tx2 = CompletableFuture.supplyAsync(() -> {
                await(lockHeld);
                tx2Started.countDown();
                try {
                    userService.updateUserRoles(adminC, List.of(userRoleId), adminB);
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            }, pool);

            tx1.get(15, TimeUnit.SECONDS);
            Throwable refused = tx2.get(15, TimeUnit.SECONDS);
            assertThat(refused).isInstanceOf(InvalidDataException.class);
            assertThat(((InvalidDataException) refused).getMessageCode()).contains("user.adminOnly");
            assertThat(enabledAdminCount()).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    private int createAdmin() {
        return transactions.execute(status -> {
            User u = TestData.user();
            u.getRoles().add(roleRepository.findById(adminRoleId).orElseThrow());
            int id = userRepository.save(u).getId();
            createdUserIds.add(id);
            return id;
        });
    }

    private int enabledAdminCount() {
        Integer count = jdbc.queryForObject("""
                SELECT count(DISTINCT u.id) FROM app_user u
                JOIN user_role ur ON ur.user_id = u.id
                JOIN role r ON r.id = ur.role_id
                WHERE u.enabled = 1 AND upper(r.role_name) = 'ADMIN'
                """, Integer.class);
        return count == null ? 0 : count;
    }

    private record Outcome(int succeeded, List<Throwable> failures) {
    }

    private Outcome race(Runnable first, Runnable second) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        List<Throwable> failures = java.util.Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CompletableFuture<Void> a = CompletableFuture.runAsync(() -> runRacer(ready, go, first, succeeded, failures), pool);
            CompletableFuture<Void> b = CompletableFuture.runAsync(() -> runRacer(ready, go, second, succeeded, failures), pool);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            CompletableFuture.allOf(a, b).get(15, TimeUnit.SECONDS);
            return new Outcome(succeeded.get(), failures);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void runRacer(CountDownLatch ready, CountDownLatch go, Runnable task,
                                 AtomicInteger succeeded, List<Throwable> failures) {
        ready.countDown();
        await(go);
        try {
            task.run();
            succeeded.incrementAndGet();
        } catch (Throwable t) {
            failures.add(t);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting on latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

package com.hnp.filemanagement.monitoring;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.User;
import com.hnp.filemanagement.identity.persistence.PermissionRepository;
import com.hnp.filemanagement.identity.persistence.RoleRepository;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.monitoring.CheckResult.Measure;
import com.hnp.filemanagement.monitoring.CheckResult.Reading;
import com.hnp.filemanagement.monitoring.CheckResult.State;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.TestData;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The alerts of roadmap 13.8: raised once, told again when worse or a day old, closed when quiet; and who is told. */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class MonitoringTest extends DatabaseSupport {

    private static final Instant START = Instant.parse("2026-12-24T08:00:00Z");

    @Autowired
    private SystemAlerts alerts;
    @Autowired
    private SystemMonitor monitor;
    @Autowired
    private List<SystemCheck> checks;
    @Autowired
    private UiMessages messages;
    @Autowired
    private MonitoringProperties properties;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RoleRepository roleRepository;
    @Autowired
    private PermissionRepository permissionRepository;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private MockMvc mockMvc;

    private User operator;
    private User other;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM system_alert");
        var role = TestData.role("OPERATOR" + TestData.nextSequence());
        role.getPermissions().add(permissionRepository.findAll().stream()
                .filter(p -> p.getPermissionName() == PermissionEnum.MONITORING_PAGE).findFirst()
                .orElseGet(() -> permissionRepository.save(TestData.permission(PermissionEnum.MONITORING_PAGE))));
        operator = TestData.user();
        operator.getRoles().add(roleRepository.save(role));
        operator = userRepository.save(operator);
        other = userRepository.save(TestData.user());
        entityManager.flush();
    }

    @Test
    @DisplayName("an alert is told once when raised, again when worse and each day, and when it is over - after five quiet minutes")
    void theLifeOfAnAlert() {
        settle(START, low(Severity.WARNING));
        settle(START.plusSeconds(60), low(Severity.WARNING));
        assertThat(told(operator)).isEqualTo(1);
        assertThat(told(other)).isZero();
        settle(START.plusSeconds(120), low(Severity.CRITICAL));
        settle(START.plusSeconds(180), low(Severity.WARNING));
        assertThat(told(operator)).as("worse is told, better is not").isEqualTo(2);

        settle(START.plusSeconds(240));
        settle(START.plusSeconds(300), low(Severity.WARNING));
        assertThat(alerts.open()).as("one good minute closes nothing").hasSize(1);
        assertThat(told(operator)).isEqualTo(2);
        settle(START.plus(Duration.ofHours(25)), low(Severity.WARNING));
        assertThat(told(operator)).as("a day on").isEqualTo(3);

        Instant quiet = START.plus(Duration.ofHours(25)).plus(SystemAlerts.QUIET);
        settle(quiet);
        assertThat(alerts.open()).isEmpty();
        assertThat(alerts.closed(10)).singleElement().satisfies(a -> {
            assertThat(a.check()).isEqualTo("disk");
            assertThat(a.raisedAt()).isEqualTo(START);
            assertThat(a.closedAt()).isEqualTo(quiet);
        });
        assertThat(told(operator)).isEqualTo(4);
        settle(quiet.plusSeconds(60), low(Severity.WARNING));
        assertThat(alerts.open()).as("again is a new one").hasSize(1);

        assertThat(alerts.removeOld(quiet.plus(Duration.ofDays(364)))).isZero();
        assertThat(alerts.removeOld(quiet.plus(Duration.ofDays(366)))).isEqualTo(1);
        assertThat(alerts.open()).hasSize(1);
    }

    @Test
    @DisplayName("one check's quiet closes no other's alerts, and two parts of one check are two alerts")
    void eachItsOwn() {
        settle(START, low(Severity.WARNING), new Problem("temp", Severity.CRITICAL, "t"));
        alerts.settle("backup", List.of(new Problem("missing", Severity.WARNING, "x".repeat(1500))), START);
        assertThat(alerts.open()).extracting(SystemAlerts.Alert::key).containsExactly("disk:temp", "backup:missing", "disk:storage");
        settle(START.plus(Duration.ofHours(1)));
        assertThat(alerts.open()).extracting(SystemAlerts.Alert::key).containsExactly("backup:missing");
    }

    @Test
    @DisplayName("a check that fails stops no other, keeps its alerts, and its numbers are no longer given; a number is what was last found")
    void aCheckThatFails() {
        Supplier<CheckResult>[] answer = new Supplier[1];
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        SystemMonitor two = new SystemMonitor(List.of(check("disk", () -> answer[0].get()),
                check("backup", () -> new CheckResult(List.of(new Reading(State.OK, "fine")), List.of(), List.of()))),
                alerts, new SystemGauges(registry), messages, properties, Clock.fixed(START, ZoneOffset.UTC));
        answer[0] = () -> new CheckResult(List.of(), List.of(low(Severity.WARNING)), List.of(new Measure("disk.free.bytes", "storage", 7)));
        two.look();
        assertThat(registry.get("filemanagement.disk.free.bytes").tag("part", "storage").gauge().value()).isEqualTo(7);
        assertThat(registry.get("filemanagement.alerts").tag("part", "disk").gauge().value()).isEqualTo(1);

        answer[0] = () -> {
            throw new IllegalStateException("no answer");
        };
        SystemMonitor.Look look = two.look();
        assertThat(look.sections()).extracting(SystemMonitor.Section::key).containsExactly("disk", "backup");
        assertThat(look.sections().getFirst().readings()).singleElement().satisfies(r -> assertThat(r.state()).isEqualTo(State.WARNING));
        assertThat(alerts.open()).hasSize(1);
        assertThat(registry.get("filemanagement.disk.free.bytes").tag("part", "storage").gauge().value()).isNaN();
    }

    @Test
    @DisplayName("every check of the application looks without failing, and the page - behind its permission - shows all of it")
    void thePage() throws Exception {
        mockMvc.perform(get("/settings/monitoring").with(as(PermissionEnum.RETENTION_PAGE))).andExpect(status().isForbidden());
        SystemMonitor.Look look = monitor.look();
        assertThat(look.sections()).extracting(SystemMonitor.Section::key)
                .containsExactlyInAnyOrder("disk", "storage", "reading", "errors", "backup", "removal", "otp");
        String failed = messages.get("monitoring.checkFailed");
        assertThat(look.sections()).allSatisfy(s -> assertThat(s.readings()).isNotEmpty().noneMatch(r -> r.text().equals(failed)));
        for (SystemCheck check : checks) {
            assertThat(messages.get("monitoring.check." + check.key())).isNotBlank();
        }
        settle(Instant.now(), low(Severity.CRITICAL));
        alerts.settle("backup", List.of(new Problem("missing", Severity.WARNING, "no backup")), START);
        alerts.settle("backup", List.of(), START.plusSeconds(600));

        String page = mockMvc.perform(get("/settings/monitoring").with(as(PermissionEnum.MONITORING_PAGE))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(page).contains("open-alerts", "closed-alerts", "check-disk", "check-backup", "badge-danger", "no backup", "monitoring-off")
                .doesNotContain("??");
    }

    private void settle(Instant at, Problem... problems) {
        alerts.settle("disk", List.of(problems), at);
    }

    private static Problem low(Severity severity) {
        return new Problem("storage", severity, "little room");
    }

    private long told(User person) {
        entityManager.flush();
        return jdbc.queryForObject("SELECT count(*) FROM notification WHERE recipient_user_id = ? AND subject_type = 'SYSTEM_ALERT'"
                + " AND link_url = '/settings/monitoring'", Long.class, person.getId());
    }

    private static SystemCheck check(String key, Supplier<CheckResult> answer) {
        return new SystemCheck() {
            @Override
            public String key() {
                return key;
            }

            @Override
            public CheckResult look(Instant now) {
                return answer.get();
            }
        };
    }

    private RequestPostProcessor as(PermissionEnum permission) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(operator.getId());
        principal.setUsername(operator.getUsername());
        principal.setPassword("irrelevant");
        principal.setEnabled(1);
        principal.setState(0);
        principal.setLoginType(1);
        principal.setPermissions(List.of(permission));
        return user(principal);
    }
}

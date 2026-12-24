package com.hnp.filemanagement.monitoring;

import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.persistence.UserRepository;
import com.hnp.filemanagement.notification.domain.NotificationKind;
import com.hnp.filemanagement.notification.domain.NotificationService;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The alerts that stand and those that are over (roadmap 13.8), in {@code system_alert}, and telling people of them: who
 * holds {@code MONITORING_PAGE} gets a notification in their inbox - and by the webhook they set for themselves - when an
 * alert is raised, when it gets worse, once a day while it stands, and when it is over. Each is a line in the log too.
 */
@Service
public class SystemAlerts {

    /** Not found for this long, an alert is over: one good minute between two bad ones does not close and raise it again. */
    static final Duration QUIET = Duration.ofMinutes(5);
    static final String PAGE = "/settings/monitoring";
    private static final int DETAIL_LENGTH = 1000;

    private static final Logger logger = LoggerFactory.getLogger(SystemAlerts.class);

    /** An alert; {@code closedAt} null while it stands. */
    public record Alert(int id, String key, Severity severity, String detail, Instant raisedAt, Instant lastSeenAt,
                        Instant notifiedAt, Instant closedAt) {

        /** The check that raised it. */
        public String check() {
            return key.substring(0, key.indexOf(':'));
        }
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final NotificationService notificationService;
    private final UserRepository userRepository;
    private final UiMessages messages;
    private final MonitoringProperties properties;

    public SystemAlerts(NamedParameterJdbcTemplate jdbc, NotificationService notificationService, UserRepository userRepository,
                        UiMessages messages, MonitoringProperties properties) {
        this.jdbc = jdbc;
        this.notificationService = notificationService;
        this.userRepository = userRepository;
        this.messages = messages;
        this.properties = properties;
    }

    /** Those that stand, the worst and then the newest first. */
    @Transactional(readOnly = true)
    public List<Alert> open() {
        return read("closed_at IS NULL ORDER BY (severity = 'CRITICAL') DESC, id DESC", Map.of());
    }

    /** The last ones that are over, newest first. */
    @Transactional(readOnly = true)
    public List<Alert> closed(int limit) {
        return read("closed_at IS NOT NULL ORDER BY closed_at DESC, id DESC LIMIT :limit", Map.of("limit", limit));
    }

    /**
     * Takes in what one check found: raises what is new, keeps what still stands, closes what has not been found for
     * {@link #QUIET}. A check that could not look is not told of here, and its alerts stay as they are.
     */
    @Transactional
    public void settle(String check, List<Problem> problems, Instant now) {
        Map<String, Alert> standing = read("closed_at IS NULL AND alert_key LIKE :check || ':%'", Map.of("check", check)).stream()
                .collect(Collectors.toMap(Alert::key, Function.identity()));
        for (Problem problem : problems) {
            String key = check + ":" + problem.part();
            Alert alert = standing.remove(key);
            if (alert == null) {
                raise(key, problem, now);
            } else {
                keep(alert, problem, now);
            }
        }
        for (Alert gone : standing.values()) {
            if (!gone.lastSeenAt().isAfter(now.minus(QUIET))) {
                close(gone, now);
            }
        }
    }

    /** Removes the closed alerts older than the retention. */
    @Transactional
    public int removeOld(Instant now) {
        return properties.retentionDays() == 0 ? 0 : jdbc.update("DELETE FROM system_alert WHERE closed_at < :before",
                Map.of("before", Timestamp.from(now.minus(Duration.ofDays(properties.retentionDays())))));
    }

    private void raise(String key, Problem problem, Instant now) {
        Integer id = jdbc.queryForObject("""
                INSERT INTO system_alert (alert_key, severity, detail, raised_at, last_seen_at, notified_at)
                VALUES (:key, :severity, :detail, :now, :now, :now) RETURNING id""", parameters(problem, now).addValue("key", key), Integer.class);
        logger.warn("alert {} raised, {}: {}", key, problem.severity(), problem.detail());
        tell(id, key, "raised", problem.detail(), now);
    }

    private void keep(Alert alert, Problem problem, Instant now) {
        boolean worse = problem.severity().compareTo(alert.severity()) > 0;
        boolean remind = properties.remindHours() > 0
                && !alert.notifiedAt().isAfter(now.minus(Duration.ofHours(properties.remindHours())));
        jdbc.update("UPDATE system_alert SET severity = :severity, detail = :detail, last_seen_at = :now"
                + (worse || remind ? ", notified_at = :now" : "") + " WHERE id = :id", parameters(problem, now).addValue("id", alert.id()));
        if (worse || remind) {
            logger.warn("alert {} {}, {}: {}", alert.key(), worse ? "is worse" : "still stands", problem.severity(), problem.detail());
            tell(alert.id(), alert.key(), worse ? "worse" : "still", problem.detail(), now);
        }
    }

    private void close(Alert alert, Instant now) {
        jdbc.update("UPDATE system_alert SET closed_at = :now WHERE id = :id", Map.of("now", Timestamp.from(now), "id", alert.id()));
        logger.info("alert {} is over", alert.key());
        tell(alert.id(), alert.key(), "over", alert.detail(), now);
    }

    private void tell(int id, String key, String what, String detail, Instant now) {
        String checkKey = "monitoring.check." + key.substring(0, key.indexOf(':'));
        String titleKey = "monitoring.alert." + what;
        String title = messages.get(titleKey, messages.get(checkKey));
        for (int userId : userRepository.findActiveUserIdsWithPermissionOrAdmin(PermissionEnum.MONITORING_PAGE)) {
            notificationService.notifyUser(userId, NotificationKind.SYSTEM, title, detail, "SYSTEM_ALERT", id, PAGE,
                    "system-alert:" + id + ":" + what + ":" + now.toEpochMilli() + ":" + userId);
        }
    }

    private static MapSqlParameterSource parameters(Problem problem, Instant now) {
        String detail = problem.detail();
        return new MapSqlParameterSource("severity", problem.severity().name()).addValue("now", Timestamp.from(now))
                .addValue("detail", detail.length() <= DETAIL_LENGTH ? detail : detail.substring(0, DETAIL_LENGTH));
    }

    private List<Alert> read(String where, Map<String, ?> parameters) {
        return jdbc.query("SELECT * FROM system_alert WHERE " + where, parameters, (rs, n) -> new Alert(rs.getInt("id"),
                rs.getString("alert_key"), Severity.valueOf(rs.getString("severity")), rs.getString("detail"),
                rs.getTimestamp("raised_at").toInstant(), rs.getTimestamp("last_seen_at").toInstant(),
                rs.getTimestamp("notified_at").toInstant(),
                rs.getTimestamp("closed_at") == null ? null : rs.getTimestamp("closed_at").toInstant()));
    }
}

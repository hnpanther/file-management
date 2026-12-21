package com.hnp.filemanagement.webhook;

import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** Resolve membership once, only when a candidate requires it, in the event transaction. */
@Service
@Transactional(readOnly = true)
public class WebhookFilters {
    private final JdbcTemplate jdbc;

    public WebhookFilters(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Choice(int id, String label) {}

    public static java.util.Map<Integer, String> labels(List<Choice> choices) {
        return choices.stream().collect(java.util.stream.Collectors.toMap(Choice::id, Choice::label));
    }

    public List<Choice> roles() {
        return jdbc.query("SELECT id, role_name FROM role ORDER BY role_name, id",
                (rs, row) -> new Choice(rs.getInt(1), rs.getString(2)));
    }

    public List<Choice> units() {
        return jdbc.query("SELECT id, name, code FROM org_unit ORDER BY name, id",
                (rs, row) -> new Choice(rs.getInt(1), rs.getString(2) + " (" + rs.getString(3) + ")"));
    }

    public WebhookConditions validate(WebhookConditions submitted) {
        WebhookConditions c = WebhookConditions.orAny(submitted);
        long minimum = c.minBytes() == null ? 0 : c.minBytes();
        if (minimum < 0 || (c.maxBytes() != null && c.maxBytes() < minimum)) {
            throw new InvalidDataException("invalid file size range", "webhook.invalid.sizes");
        }
        if ((c.actorRoleId() != null && !jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM role WHERE id = ?)", Boolean.class, c.actorRoleId()))
                || (c.actorUnitId() != null && !jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM org_unit WHERE id = ?)", Boolean.class, c.actorUnitId()))) {
            throw new InvalidDataException("unknown actor filter", "webhook.invalid.actor");
        }
        return c;
    }

    public Supplier<WebhookConditions.Actor> actor(Integer userId) {
        return new Supplier<>() {
            private WebhookConditions.Actor value;

            @Override
            public WebhookConditions.Actor get() {
                if (value == null) value = load(userId);
                return value;
            }
        };
    }

    private WebhookConditions.Actor load(Integer id) {
        if (id == null) return new WebhookConditions.Actor(null, Set.of());
        return jdbc.query("""
                SELECT u.org_unit_id, ur.role_id
                FROM app_user u LEFT JOIN user_role ur ON ur.user_id = u.id
                WHERE u.id = ?
                """, rs -> {
            Integer unit = null;
            Set<Integer> roles = new HashSet<>();
            while (rs.next()) {
                unit = (Integer) rs.getObject(1);
                Integer role = (Integer) rs.getObject(2);
                if (role != null) roles.add(role);
            }
            return new WebhookConditions.Actor(unit, Set.copyOf(roles));
        }, id);
    }
}

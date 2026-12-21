package com.hnp.filemanagement.webhook;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.util.Set;
import java.util.function.Supplier;

/** Inclusive bounds on a single format. A null constraint matches all values. */
@Embeddable
public record WebhookConditions(@Column(name = "min_bytes") Long minBytes,
                                @Column(name = "max_bytes") Long maxBytes,
                                @Column(name = "actor_role_id") Integer actorRoleId,
                                @Column(name = "actor_unit_id") Integer actorUnitId) {
    public static final WebhookConditions ANY = new WebhookConditions(null, null, null, null);

    public static WebhookConditions orAny(WebhookConditions conditions) {
        return conditions == null ? ANY : conditions;
    }

    public boolean acceptsSize(long size) {
        return (minBytes == null || size >= minBytes) && (maxBytes == null || size <= maxBytes);
    }

    record Actor(Integer unitId, Set<Integer> roleIds) {}

    boolean acceptsActor(Supplier<Actor> actor) {
        return (actorRoleId == null || actor.get().roleIds().contains(actorRoleId))
                && (actorUnitId == null || actorUnitId.equals(actor.get().unitId()));
    }
}

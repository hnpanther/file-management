package com.hnp.filemanagement.ims.core.domain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;

/**
 * Concurrency-safe atomic code issuance (roadmap 8.15 CORE-06, DOC-AC-01).
 *
 * <p>Uses PostgreSQL {@code INSERT ... ON CONFLICT DO UPDATE SET last_value = last_value + 1 RETURNING}
 * inside the caller's transaction — never {@code MAX() + 1} — guaranteeing two concurrent requests
 * never issue the same document, audit, finding, or CAPA code.
 */
@Service
public class ImsNumberingService {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public ImsNumberingService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional
    public long nextNumber(String scopeKey) {
        String key = scopeKey.trim().toUpperCase();
        Long next = jdbcTemplate.queryForObject("""
                INSERT INTO ims_number_sequence (scope_key, last_value, updated_at)
                VALUES (?, 1, ?)
                ON CONFLICT (scope_key)
                DO UPDATE SET last_value = ims_number_sequence.last_value + 1,
                              updated_at = EXCLUDED.updated_at
                RETURNING last_value
                """, Long.class, key, Timestamp.from(Instant.now(clock)));
        return next == null ? 1L : next;
    }

    /** Formats e.g. {@code AUD-1405-001} or {@code PR-QLT-001}. */
    @Transactional
    public String nextCode(String prefix, String scopeSuffix) {
        String cleanPrefix = prefix.trim().toUpperCase();
        String scope = (scopeSuffix == null || scopeSuffix.isBlank())
                ? cleanPrefix
                : cleanPrefix + "-" + scopeSuffix.trim().toUpperCase();
        long n = nextNumber(scope);
        return String.format("%s-%03d", scope, n);
    }
}

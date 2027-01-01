package com.hnp.filemanagement.storage;

import com.hnp.filemanagement.shared.config.FileManagementProperties;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Durable queue of purged storage objects and file directories waiting for physical removal
 * ({@code storage_removal}, {@code V3.47}, issues 189 and 190).
 *
 * <p>Rows are inserted inside the purge's own transaction ({@link Propagation#MANDATORY}), so a
 * rolled-back purge enqueues nothing and a committed purge can never lose its removal work to a
 * crash, restart, or object-store outage. Each row waits {@code filemanagement.storage.remove-after-hours}
 * (24 hours by default) before {@link BlobRemovalWorker} deletes the bytes, giving a nightly backup
 * taken around a purge a safe window in which every referenced object still exists on disk or in S3.
 */
@Service
public class BlobRemovals {

    /** Whether an entry names one revision's object key or one file's whole directory. */
    public enum Kind {
        OBJECT,
        DIRECTORY
    }

    /** One queued removal row. */
    public record Entry(int id, Kind kind, String address, int fileInfoId, Integer fileDetailsId,
                        int trashEntryId, Instant requestedAt, Instant dueAt, int attempts, String lastError) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final FileManagementProperties properties;
    private final Clock clock;

    public BlobRemovals(NamedParameterJdbcTemplate jdbc, FileManagementProperties properties, Clock clock) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    /** Enqueues a purged file's directory for deferred removal inside the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueDirectory(String directory, int fileInfoId, int trashEntryId) {
        enqueue(Kind.DIRECTORY, directory, fileInfoId, null, trashEntryId);
    }

    /** Enqueues a single purged revision's object key for deferred removal inside the caller's transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueObject(String storageKey, int fileInfoId, int fileDetailsId, int trashEntryId) {
        enqueue(Kind.OBJECT, storageKey, fileInfoId, fileDetailsId, trashEntryId);
    }

    private void enqueue(Kind kind, String address, int fileInfoId, Integer fileDetailsId, int trashEntryId) {
        // Truncate to whole seconds to match TIMESTAMPTZ(0) so PostgreSQL never rounds a
        // zero-delay due_at up into the next second.
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.SECONDS);
        Instant dueAt = now.plus(Duration.ofHours(properties.storage().removeAfterHours()));
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("kind", kind.name())
                .addValue("address", address)
                .addValue("fileInfoId", fileInfoId)
                .addValue("fileDetailsId", fileDetailsId, Types.INTEGER)
                .addValue("trashEntryId", trashEntryId)
                .addValue("requestedAt", Timestamp.from(now))
                .addValue("dueAt", Timestamp.from(dueAt));
        jdbc.update("""
                INSERT INTO storage_removal
                    (kind, address, file_info_id, file_details_id, trash_entry_id, requested_at, due_at)
                VALUES
                    (:kind, :address, :fileInfoId, :fileDetailsId, :trashEntryId, :requestedAt, :dueAt)
                """, params);
    }

    /** Up to {@code limit} due rows, oldest due first. */
    public List<Entry> findDue(Instant now, int limit) {
        return jdbc.query("""
                SELECT id, kind, address, file_info_id, file_details_id, trash_entry_id,
                       requested_at, due_at, attempts, last_error
                FROM storage_removal
                WHERE due_at <= :now
                ORDER BY due_at, id
                LIMIT :limit
                """, Map.of("now", Timestamp.from(now), "limit", limit), BlobRemovals::mapRow);
    }

    /**
     * Defence-in-depth check before touching storage: refuses deletion if the database still
     * references the file or revision (for example, if a row were inserted manually or a restore
     * somehow resurrected the same id).
     */
    public boolean isStillReferenced(Entry entry) {
        if (entry.kind() == Kind.OBJECT) {
            if (entry.fileDetailsId() != null && Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM file_details WHERE id = :id)",
                    Map.of("id", entry.fileDetailsId()), Boolean.class))) {
                return true;
            }
            return Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM file_details WHERE storage_key = :key)",
                    Map.of("key", entry.address()), Boolean.class));
        }
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM file_info WHERE id = :id)",
                Map.of("id", entry.fileInfoId()), Boolean.class));
    }

    /** Marks a removal row done by deleting it. */
    public void complete(int id) {
        jdbc.update("DELETE FROM storage_removal WHERE id = :id", Map.of("id", id));
    }

    /** Records a non-outage failure and pushes {@code due_at} forward for retry with backoff. */
    public void recordFailure(int id, int attempts, Instant nextDueAt, String lastError) {
        String truncated = lastError == null ? null : lastError.substring(0, Math.min(lastError.length(), 200));
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("attempts", attempts)
                .addValue("dueAt", Timestamp.from(nextDueAt))
                .addValue("lastError", truncated, Types.VARCHAR);
        jdbc.update("""
                UPDATE storage_removal
                SET attempts = :attempts, due_at = :dueAt, last_error = :lastError
                WHERE id = :id
                """, params);
    }

    /** Total rows currently waiting in {@code storage_removal} (both within wait window and overdue). */
    public long countWaiting() {
        Long count = jdbc.queryForObject("SELECT count(*) FROM storage_removal", Map.of(), Long.class);
        return count == null ? 0L : count;
    }

    /** Earliest {@code due_at} among rows overdue before {@code cutoff}, if any. */
    public Optional<Instant> oldestDueBefore(Instant cutoff) {
        Timestamp oldest = jdbc.queryForObject(
                "SELECT min(due_at) FROM storage_removal WHERE due_at < :cutoff",
                Map.of("cutoff", Timestamp.from(cutoff)), Timestamp.class);
        return Optional.ofNullable(oldest).map(Timestamp::toInstant);
    }

    private static Entry mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new Entry(
                rs.getInt("id"),
                Kind.valueOf(rs.getString("kind")),
                rs.getString("address"),
                rs.getInt("file_info_id"),
                rs.getObject("file_details_id", Integer.class),
                rs.getInt("trash_entry_id"),
                rs.getTimestamp("requested_at").toInstant(),
                rs.getTimestamp("due_at").toInstant(),
                rs.getInt("attempts"),
                rs.getString("last_error"));
    }
}

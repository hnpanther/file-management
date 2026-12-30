package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.shared.util.JalaliDate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * What must not be deleted yet, and what refuses it (roadmap 13.5). Asked by {@code Trash} for every delete, by
 * {@link RetentionPurgeGuard} for every purge, and by whatever moves a file or a folder or changes a folder's class -
 * so that nothing leaves a rule or a hold by being moved from under it and deleted there.
 *
 * <p><b>With no rule and no hold</b>, one statement over two empty tables is all a delete or a move pays.
 *
 * <p><b>A hold placed while a delete runs</b> may find the file in the bin a moment later: nothing is lost by it, for the
 * purge asks again, of the place it was deleted from - and nothing leaves the bin but by a restore or a purge.
 */
@Component
public class RetentionProtection {

    /**
     * What keeps a file, or the files of a folder.
     *
     * @param held       files a hold names, or a folder above them - or the folder itself
     * @param kept       files a rule still keeps
     * @param keptUntil  the latest end of a rule's time over all of them, passed or not; null when no rule covers any
     * @param ruleTitle  that rule
     */
    public record Standing(long held, long kept, Instant keptUntil, String ruleTitle) {

        static final Standing FREE = new Standing(0, 0, null, null);

        public boolean onHold() {
            return held > 0;
        }

        /** Whether anything refuses a delete now. */
        public boolean refusesDelete() {
            return held > 0 || kept > 0;
        }
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final JalaliDate jalali;
    private final Clock clock;

    public RetentionProtection(NamedParameterJdbcTemplate jdbc, JalaliDate jalali, Clock clock) {
        this.jdbc = jdbc;
        this.jalali = jalali;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ what stands

    /** What keeps this file, every revision of it - for its page, its delete and its purge. */
    public Standing ofFile(int fileInfoId) {
        return standing("d.id = (SELECT folder_id FROM file_info WHERE id = :id)", "f.id = :id",
                new MapSqlParameterSource("id", fileInfoId));
    }

    /** What keeps this one revision. */
    public Standing ofRevision(int fileDetailsId) {
        return standing("d.id = (SELECT g.folder_id FROM file_info g JOIN file_details w ON w.file_info_id = g.id WHERE w.id = :id)",
                "v.id = :id", new MapSqlParameterSource("id", fileDetailsId));
    }

    /** What keeps anything at or beneath this folder. */
    public Standing ofTree(String folderPath) {
        return standing("d.path LIKE :prefix || '%'", "true", new MapSqlParameterSource("prefix", folderPath));
    }

    private Standing standing(String folders, String files, MapSqlParameterSource parameters) {
        if (nothingIsKept()) {
            return Standing.FREE;
        }
        String sql = """
                WITH place AS MATERIALIZED (SELECT d.id, %s AS path FROM folder d WHERE %s),
                kept AS MATERIALIZED (
                    SELECT DISTINCT ON (p.id) p.id, r.keep_months, r.title
                    FROM place p JOIN retention_rule r ON %s
                    ORDER BY p.id, r.keep_months DESC, r.id),
                standing AS (
                    SELECT f.id, %s AS until, k.title, %s AS held
                    FROM place p JOIN file_info f ON f.folder_id = p.id
                    LEFT JOIN file_details v ON v.file_info_id = f.id
                    LEFT JOIN kept k ON k.id = p.id
                    WHERE %s)
                SELECT count(DISTINCT id) FILTER (WHERE held) AS held,
                       count(DISTINCT id) FILTER (WHERE until > :now) AS kept,
                       max(until) AS until, (array_agg(title ORDER BY until DESC NULLS LAST))[1] AS title,
                       EXISTS (SELECT 1 FROM place p JOIN legal_hold_item i ON %s
                               JOIN legal_hold h ON h.id = i.hold_id AND h.released_at IS NULL) AS folder_held
                FROM standing""".formatted(RetentionSql.placeOf("d"), folders, RetentionSql.covers("r", "p.path"),
                RetentionSql.until("v", "k.keep_months"), RetentionSql.held("f", "p.path"), files,
                RetentionSql.on("p.path", "i.folder_id"));
        return jdbc.queryForObject(sql, parameters.addValue("now", Timestamp.from(Instant.now(clock))), (rs, n) -> {
            Timestamp until = rs.getTimestamp("until");
            // A folder held and empty is held too: a hold stops every delete.
            long held = Math.max(rs.getLong("held"), rs.getBoolean("folder_held") ? 1 : 0);
            return new Standing(held, rs.getLong("kept"), until == null ? null : until.toInstant(), rs.getString("title"));
        });
    }

    private boolean nothingIsKept() {
        return !Boolean.TRUE.equals(jdbc.getJdbcOperations().queryForObject(
                "SELECT EXISTS (SELECT 1 FROM retention_rule) OR EXISTS (SELECT 1 FROM legal_hold WHERE released_at IS NULL)",
                Boolean.class));
    }

    // ------------------------------------------------------------------ a delete

    /** @throws RetainedException the file is on hold, or a rule still keeps one of its revisions */
    public void requireFileDeletable(int fileInfoId) {
        refuse("file id=" + fileInfoId, ofFile(fileInfoId));
    }

    /** @throws RetainedException the revision's file is on hold, or a rule still keeps the revision */
    public void requireRevisionDeletable(int fileDetailsId) {
        refuse("revision id=" + fileDetailsId, ofRevision(fileDetailsId));
    }

    private void refuse(String what, Standing standing) {
        if (standing.onHold()) {
            throw new RetainedException(what + " is on legal hold", "retention.refused.held");
        }
        if (standing.kept() > 0) {
            throw new RetainedException(what + " is kept until " + standing.keptUntil(), "retention.refused.kept",
                    standing.ruleTitle(), jalali.format(standing.keptUntil()));
        }
    }

    /** @throws RetainedException anything at or beneath the folder is on hold, or a rule still keeps a file of it */
    public void requireTreeDeletable(int folderId, String folderPath) {
        Standing standing = ofTree(folderPath);
        if (standing.onHold()) {
            throw new RetainedException("folder id=" + folderId + " is, or holds, what is on legal hold",
                    "retention.refused.treeHeld");
        }
        if (standing.kept() > 0) {
            throw new RetainedException("folder id=" + folderId + " holds " + standing.kept() + " file(s) still kept, the last until "
                    + standing.keptUntil(), "retention.refused.treeKept", standing.kept(), jalali.format(standing.keptUntil()));
        }
    }

    // ------------------------------------------------------------------ a move

    /**
     * Refuses a file's move, or its restore, to a folder where a hold on a folder above it now, or the rule that keeps
     * it, would no longer reach it. A hold that names the file itself goes with it.
     *
     * @throws RetainedException it would
     */
    public void requireFileMayMoveTo(int fileInfoId, String targetPath) {
        requireStays(
                """
                SELECT d.id, %s AS before, CAST(:target AS varchar) AS after
                FROM folder d
                WHERE d.id = (SELECT folder_id FROM file_info WHERE id = :id)
                """.formatted(RetentionSql.placeOf("d")),
                "f.id = :id",
                new MapSqlParameterSource("id", fileInfoId).addValue("target", targetPath), -1, null,
                "file id=" + fileInfoId);
    }

    /**
     * Refuses restoring a single revision to a folder where an active folder legal hold or an
     * unexpired retention rule covering its current place (its recycle-bin origin) would no longer
     * reach it (issue 185). A hold naming the file itself stays with it.
     *
     * @throws RetainedException it would
     */
    public void requireRevisionMayMoveTo(int fileDetailsId, String targetPath) {
        requireStays(
                """
                SELECT d.id, %s AS before, CAST(:target AS varchar) AS after
                FROM folder d
                WHERE d.id = (SELECT g.folder_id FROM file_info g JOIN file_details w ON w.file_info_id = g.id WHERE w.id = :id)
                """.formatted(RetentionSql.placeOf("d")),
                "v.id = :id",
                new MapSqlParameterSource("id", fileDetailsId).addValue("target", targetPath), -1, null,
                "revision id=" + fileDetailsId);
    }

    /**
     * {@link #requireFileMayMoveTo} for a folder with everything beneath it — including separately
     * binned entries whose {@code origin_folder_id} sits in the moving or restoring subtree and
     * whose {@code origin_path} {@code TrashEntryRepository.followOrigins} will rewrite (issue 186).
     */
    public void requireTreeMayMoveTo(int folderId, String path, String newPath) {
        String place = RetentionSql.placeOf("d");
        String movedQuery = """
                SELECT d.id, %1$s AS before, CAST(:target AS varchar) || substr(d.path, :length + 1) AS after
                FROM folder d
                WHERE d.path LIKE :prefix || '%%'
                UNION ALL
                SELECT d.id, %1$s AS before,
                       CAST(:target AS varchar) || substr(ofo.path, :length + 1) || substr(d.path, 2) AS after
                FROM folder ofo
                JOIN trash_entry e ON e.origin_folder_id = ofo.id
                JOIN folder d ON d.path LIKE '/0/' || e.holder_folder_id || '/%%'
                WHERE ofo.path LIKE :prefix || '%%'
                  AND d.path NOT LIKE :prefix || '%%'
                """.formatted(place);
        requireStays(movedQuery, "true",
                new MapSqlParameterSource("prefix", path).addValue("target", newPath).addValue("length", path.length()),
                -1, null, "folder id=" + folderId);
    }

    /**
     * Refuses another class - or none - on a folder while a rule of the class it has still keeps a
     * file beneath it, including files and revisions previously deleted from beneath it into the
     * recycle bin (issue 186).
     *
     * @throws RetainedException one does
     */
    public void requireClassMayBecome(int folderId, String path, Integer newClassId) {
        String place = RetentionSql.placeOf("d");
        String movedQuery = """
                SELECT d.id, %1$s AS before, %1$s AS after
                FROM folder d
                WHERE d.path LIKE :prefix || '%%'
                UNION ALL
                SELECT d.id, %1$s AS before, %1$s AS after
                FROM trash_entry e
                JOIN folder d ON d.path LIKE '/0/' || e.holder_folder_id || '/%%'
                WHERE %2$s
                  AND d.path NOT LIKE :prefix || '%%'
                """.formatted(place, RetentionSql.on("e.origin_path", ":changed"));
        requireStays(movedQuery, "true", new MapSqlParameterSource("prefix", path), folderId, newClassId,
                "folder id=" + folderId);
    }

    /**
     * Checks whether permanently purging a binned folder entry (removing every folder under
     * {@code holderPath}) would drop an active legal hold or shorten an unexpired retention rule —
     * folder-scoped, class-only, or ancestor-scoped class rule — for any surviving recycle-bin
     * entry (issues 168, 187). Returns empty when every surviving entry either has already expired
     * or keeps an equal-or-longer term through surviving ancestors.
     */
    Optional<String> reasonFolderPurgeWouldDropProtection(int entryId, String holderPath) {
        if (nothingIsKept()) {
            return Optional.empty();
        }
        String excluded = "SELECT id FROM purged_folders";
        String sql = """
                WITH purged_folders AS MATERIALIZED (
                    SELECT id FROM folder WHERE path LIKE :holderPath || '%%'
                ),
                affected AS MATERIALIZED (
                    SELECT DISTINCT d.id, %s AS path
                    FROM trash_entry e
                    JOIN folder d ON d.path LIKE '/0/' || e.holder_folder_id || '/%%'
                    WHERE e.id <> :entryId
                      AND NOT EXISTS (
                          SELECT 1 FROM file_info fi
                          JOIN folder fd ON fd.id = fi.folder_id
                          WHERE fi.id = e.original_file_info_id AND fd.path LIKE :holderPath || '%%'
                      )
                      AND EXISTS (
                          SELECT 1 FROM purged_folders pf
                          WHERE strpos(e.origin_path, '/' || pf.id || '/') > 0
                      )
                ),
                months AS MATERIALIZED (
                    SELECT a.id,
                           (SELECT max(r.keep_months) FROM retention_rule r WHERE %s) AS before_months,
                           (SELECT max(r.keep_months) FROM retention_rule r WHERE %s) AS after_months
                    FROM affected a
                )
                SELECT EXISTS (
                           SELECT 1 FROM legal_hold_item i
                           JOIN legal_hold h ON h.id = i.hold_id AND h.released_at IS NULL
                           JOIN purged_folders pf ON i.folder_id = pf.id
                       ) AS folder_held,
                       (SELECT max(%s) FROM months m
                        JOIN file_info fi ON fi.folder_id = m.id
                        JOIN file_details v ON v.file_info_id = fi.id
                        WHERE m.before_months > coalesce(m.after_months, 0)) AS until
                """.formatted(
                RetentionSql.placeOf("d"),
                RetentionSql.covers("r", "a.path"),
                RetentionSql.coversExcluding("r", "a.path", excluded),
                RetentionSql.until("v", "m.before_months"));
        MapSqlParameterSource params = new MapSqlParameterSource("entryId", entryId)
                .addValue("holderPath", holderPath);
        Instant now = Instant.now(clock);
        return jdbc.queryForObject(sql, params, (rs, n) -> {
            if (rs.getBoolean("folder_held")) {
                return Optional.of("a folder in it is on legal hold");
            }
            Timestamp until = rs.getTimestamp("until");
            if (until != null && until.toInstant().isAfter(now)) {
                return Optional.of("a retention rule covering surviving recycle bin entries until "
                        + until.toInstant() + " depends on a folder in it");
            }
            return Optional.empty();
        });
    }

    private void requireStays(String movedQuery, String files, MapSqlParameterSource parameters, int changed,
                              Integer newClass, String what) {
        if (nothingIsKept()) {
            return;
        }
        String sql = """
                WITH moved AS MATERIALIZED (%s),
                months AS MATERIALIZED (
                    SELECT m.id, (SELECT max(r.keep_months) FROM retention_rule r WHERE %s) AS before,
                           (SELECT max(r.keep_months) FROM retention_rule r WHERE %s) AS after
                    FROM moved m)
                SELECT EXISTS (SELECT 1 FROM moved m JOIN legal_hold_item i ON %s AND NOT (%s)
                               JOIN legal_hold h ON h.id = i.hold_id AND h.released_at IS NULL) AS held,
                       (SELECT max(%s) FROM months m JOIN file_info f ON f.folder_id = m.id
                               JOIN file_details v ON v.file_info_id = f.id
                        WHERE m.before > coalesce(m.after, 0) AND %s) AS until
                """.formatted(movedQuery, RetentionSql.covers("r", "m.before"),
                RetentionSql.wouldCover("r", "m.after"), RetentionSql.on("m.before", "i.folder_id"),
                RetentionSql.on("m.after", "i.folder_id"), RetentionSql.until("v", "m.before"), files);
        parameters.addValue("changed", changed).addValue("newClass", newClass, Types.INTEGER);
        Instant now = Instant.now(clock);
        jdbc.query(sql, parameters, rs -> {
            if (rs.getBoolean("held")) {
                throw new RetainedException(what + " would leave a folder on legal hold", "retention.refused.leavesHold");
            }
            Timestamp until = rs.getTimestamp("until");
            if (until != null && until.toInstant().isAfter(now)) {
                throw new RetainedException(what + " would leave the rule that keeps it until " + until.toInstant(),
                        "retention.refused.leavesRule", jalali.format(until.toInstant()));
            }
        });
    }
}

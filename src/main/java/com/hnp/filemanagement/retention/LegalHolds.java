package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.file.domain.FileHistoryService;
import com.hnp.filemanagement.file.domain.FileInfo;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderClassLock;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Legal holds (roadmap 13.5): each a reason, and the folders and files nothing may delete while it stands - whatever
 * rule keeps them, or none. A hold is released, with a word why, and stays on the list; it is never removed. Each step
 * is in the action history.
 */
@Service
@Transactional(readOnly = true)
public class LegalHolds {

    /** What a hold's page lists of what it names. */
    static final int ITEMS_SHOWN = 500;
    private static final int TITLE_LENGTH = 200;
    private static final int REASON_LENGTH = 1000;
    private static final int ITEM_TITLE_LENGTH = 1200;

    /** A hold; {@code releasedAt} null while it stands. */
    public record Hold(int id, String title, String reason, Instant placedAt, String placedBy, Instant releasedAt,
                       String releasedBy, String releaseNote, int items) {

        public boolean active() {
            return releasedAt == null;
        }
    }

    /** What a hold names: a folder, a file - or neither any more, what it named being purged after the release. */
    public record Item(int id, Integer folderId, Integer fileInfoId, String title, Instant addedAt, String addedBy) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final RetentionTargets targets;
    private final FileHistoryService fileHistoryService;
    private final ActionHistoryService actionHistoryService;
    private final FolderClassLock folderClassLock;
    private final Clock clock;

    public LegalHolds(NamedParameterJdbcTemplate jdbc, RetentionTargets targets, FileHistoryService fileHistoryService,
                      ActionHistoryService actionHistoryService, FolderClassLock folderClassLock, Clock clock) {
        this.jdbc = jdbc;
        this.targets = targets;
        this.fileHistoryService = fileHistoryService;
        this.actionHistoryService = actionHistoryService;
        this.folderClassLock = folderClassLock;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ reading

    /** Every hold: those that stand first, the newest of each first. */
    public List<Hold> all() {
        return read("", Map.of());
    }

    /** Those that stand - what a file may be put under. */
    public List<Hold> active() {
        return read("WHERE h.released_at IS NULL", Map.of());
    }

    public Hold one(int id) {
        return read("WHERE h.id = :id", Map.of("id", id)).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("legal hold not found, id=" + id));
    }

    private List<Hold> read(String where, Map<String, ?> parameters) {
        return jdbc.query("""
                SELECT h.*, p.username AS placed_by_name, r.username AS released_by_name,
                       (SELECT count(*) FROM legal_hold_item i WHERE i.hold_id = h.id) AS items
                FROM legal_hold h JOIN app_user p ON p.id = h.placed_by LEFT JOIN app_user r ON r.id = h.released_by
                %s ORDER BY (h.released_at IS NOT NULL), h.id DESC""".formatted(where), parameters, (rs, n) -> new Hold(
                rs.getInt("id"), rs.getString("title"), rs.getString("reason"), instant(rs, "placed_at"),
                rs.getString("placed_by_name"), instant(rs, "released_at"), rs.getString("released_by_name"),
                rs.getString("release_note"), rs.getInt("items")));
    }

    /** What the hold names, the newest {@value #ITEMS_SHOWN} of it. */
    public List<Item> items(int holdId) {
        return readItems("ORDER BY i.id DESC LIMIT :limit", Map.of("id", holdId, "limit", ITEMS_SHOWN));
    }

    private List<Item> readItems(String rest, Map<String, ?> parameters) {
        return jdbc.query("""
                SELECT i.*, u.username FROM legal_hold_item i JOIN app_user u ON u.id = i.added_by
                WHERE i.hold_id = :id\s""" + rest, parameters,
                (rs, n) -> new Item(rs.getInt("id"), rs.getObject("folder_id", Integer.class),
                        rs.getObject("file_info_id", Integer.class), rs.getString("title"), instant(rs, "added_at"),
                        rs.getString("username")));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    // ------------------------------------------------------------------ placing and releasing

    /** A new hold, naming nothing yet. */
    @Transactional
    public int place(String title, String reason, int principalId) {
        String heading = RetentionTargets.required(title, TITLE_LENGTH, "retention.invalid.title");
        String why = RetentionTargets.required(reason, REASON_LENGTH, "retention.invalid.reason");
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update("INSERT INTO legal_hold (title, reason, placed_at, placed_by) VALUES (:title, :reason, :now, :principalId)",
                now(principalId).addValue("title", heading).addValue("reason", why), key, new String[]{"id"});
        int id = Objects.requireNonNull(key.getKey()).intValue();
        actionHistoryService.saveActionHistory(EntityEnum.LegalHold, id, ActionEnum.CREATE, principalId,
                "PLACE LEGAL_HOLD", "PLACE legal hold id=" + id + ": " + heading);
        return id;
    }

    /** The folder, with everything at and beneath it now and later. */
    @Transactional
    public void holdFolder(int holdId, int folderId, int principalId) {
        // Serialise hold placement against concurrent purges, moves, and restores (issue 193).
        folderClassLock.exclusive();
        requireStanding(holdId);
        Folder folder = targets.requireFolder(folderId, principalId);
        add(holdId, folderId, null, fileHistoryService.titleOf(folder), principalId);
    }

    /** The file, every revision of it, wherever it is moved. */
    @Transactional
    public void holdFile(int holdId, int fileInfoId, int principalId) {
        // Serialise hold placement against concurrent purges, moves, and restores (issue 193).
        folderClassLock.exclusive();
        requireStanding(holdId);
        FileInfo file = targets.requireFile(fileInfoId, principalId);
        add(holdId, null, fileInfoId, fileHistoryService.titleOf(file.getFolder()) + " / " + file.getFileName(), principalId);
    }

    private void add(int holdId, Integer folderId, Integer fileInfoId, String title, int principalId) {
        int added = jdbc.update("""
                INSERT INTO legal_hold_item (hold_id, folder_id, file_info_id, title, added_at, added_by)
                VALUES (:holdId, :folderId, :fileInfoId, :title, :now, :principalId) ON CONFLICT DO NOTHING""",
                now(principalId).addValue("holdId", holdId).addValue("folderId", folderId, Types.INTEGER)
                        .addValue("fileInfoId", fileInfoId, Types.INTEGER)
                        .addValue("title", title.substring(0, Math.min(title.length(), ITEM_TITLE_LENGTH))));
        if (added > 0) {
            actionHistoryService.saveActionHistory(EntityEnum.LegalHold, holdId, ActionEnum.UPDATE_VALUES, principalId,
                    "ADD TO LEGAL_HOLD", "ADD " + what(folderId, fileInfoId) + " to legal hold id=" + holdId);
        }
    }

    /** Takes one folder or file out of a hold that stands: it was named by mistake. */
    @Transactional
    public void removeItem(int holdId, int itemId, int principalId) {
        requireStanding(holdId);
        // Asked for by itself: a hold may name more than the page shows (issue 169).
        Item item = readItems("AND i.id = :itemId", Map.of("id", holdId, "itemId", itemId)).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("item id=" + itemId + " of legal hold id=" + holdId + " not found"));
        jdbc.update("DELETE FROM legal_hold_item WHERE id = :id", Map.of("id", itemId));
        actionHistoryService.saveActionHistory(EntityEnum.LegalHold, holdId, ActionEnum.UPDATE_VALUES, principalId,
                "REMOVE FROM LEGAL_HOLD", "REMOVE " + what(item.folderId(), item.fileInfoId()) + " from legal hold id=" + holdId);
    }

    /** Ends the hold: what it names may be deleted again, unless another hold or a rule keeps it. */
    @Transactional
    public void release(int holdId, String note, int principalId) {
        requireStanding(holdId);
        String why = RetentionTargets.required(note, REASON_LENGTH, "retention.invalid.releaseNote");
        jdbc.update("UPDATE legal_hold SET released_at = :now, released_by = :principalId, release_note = :note WHERE id = :id",
                now(principalId).addValue("note", why).addValue("id", holdId));
        actionHistoryService.saveActionHistory(EntityEnum.LegalHold, holdId, ActionEnum.UPDATE_CHANGE_STATE, principalId,
                "RELEASE LEGAL_HOLD", "RELEASE legal hold id=" + holdId);
    }

    /** The hold, its row locked - so that nothing is added to one being released. */
    private void requireStanding(int holdId) {
        List<Boolean> released = jdbc.queryForList("SELECT released_at IS NOT NULL FROM legal_hold WHERE id = :id FOR UPDATE",
                Map.of("id", holdId), Boolean.class);
        if (released.isEmpty()) {
            throw new ResourceNotFoundException("legal hold not found, id=" + holdId);
        }
        if (Boolean.TRUE.equals(released.getFirst())) {
            throw new InvalidDataException("legal hold id=" + holdId + " is released", "retention.invalid.released");
        }
    }

    private MapSqlParameterSource now(int principalId) {
        return new MapSqlParameterSource("now", Timestamp.from(Instant.now(clock))).addValue("principalId", principalId);
    }

    private static String what(Integer folderId, Integer fileInfoId) {
        return folderId != null ? "folder id=" + folderId : fileInfoId != null ? "file id=" + fileInfoId : "what is gone";
    }
}

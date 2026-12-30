package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.file.domain.FileHistoryService;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderClassLock;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The retention rules (roadmap 13.5): for how many months the files of a folder, of a folder class, or of a class
 * beneath a folder are kept. A rule made, changed or removed holds from that moment, for what is there already as for
 * what comes; who did it, and what it said before, is in the action history.
 */
@Service
@Transactional(readOnly = true)
public class RetentionRules {

    /** A century: the longest a rule may ask. */
    static final int MOST_MONTHS = 1200;
    private static final int TITLE_LENGTH = 200;
    private static final int NOTE_LENGTH = 1000;

    /** A rule, with what it covers as a person reads it; each of the folder and the class null when it names none. */
    public record Rule(int id, String title, Integer folderId, String folderTitle, Integer classId, String classTitle,
                       int keepMonths, String note) {

        /** Whole years, or null when it is not that. */
        public Integer years() {
            return keepMonths % 12 == 0 ? keepMonths / 12 : null;
        }
    }

    /** A rule as the form posts it: {@code amount} of {@code unit}, months or years. */
    public record Draft(String title, Integer folderId, Integer classId, Integer amount, Unit unit, String note) {
    }

    public enum Unit {
        MONTHS(1), YEARS(12);

        private final int months;

        Unit(int months) {
            this.months = months;
        }
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final FolderRepository folderRepository;
    private final FileHistoryService fileHistoryService;
    private final RetentionTargets targets;
    private final ActionHistoryService actionHistoryService;
    private final FolderClassLock folderClassLock;
    private final Clock clock;

    public RetentionRules(NamedParameterJdbcTemplate jdbc, FolderRepository folderRepository, FileHistoryService fileHistoryService,
                          RetentionTargets targets, ActionHistoryService actionHistoryService,
                          FolderClassLock folderClassLock, Clock clock) {
        this.jdbc = jdbc;
        this.folderRepository = folderRepository;
        this.fileHistoryService = fileHistoryService;
        this.targets = targets;
        this.actionHistoryService = actionHistoryService;
        this.folderClassLock = folderClassLock;
        this.clock = clock;
    }

    /** Every rule, the longest first. */
    public List<Rule> all() {
        return read("", new MapSqlParameterSource());
    }

    public Rule one(int id) {
        return read("WHERE r.id = :id", new MapSqlParameterSource("id", id)).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("retention rule not found, id=" + id));
    }

    private List<Rule> read(String where, MapSqlParameterSource parameters) {
        List<Rule> rules = jdbc.query("""
                SELECT r.id, r.title, r.folder_id, r.class_id, c.title AS class_title, r.keep_months, r.note
                FROM retention_rule r LEFT JOIN folder_class c ON c.id = r.class_id %s
                ORDER BY r.keep_months DESC, r.id""".formatted(where), parameters, (rs, n) -> new Rule(rs.getInt("id"),
                rs.getString("title"), rs.getObject("folder_id", Integer.class), null, rs.getObject("class_id", Integer.class),
                rs.getString("class_title"), rs.getInt("keep_months"), rs.getString("note")));
        Map<Integer, Folder> folders = folderRepository.findAllById(rules.stream().map(Rule::folderId).filter(Objects::nonNull)
                .distinct().toList()).stream().collect(Collectors.toMap(Folder::getId, Function.identity()));
        fileHistoryService.titlesOf(folders.values());
        return rules.stream().map(r -> r.folderId() == null ? r : new Rule(r.id(), r.title(), r.folderId(),
                fileHistoryService.titleOf(folders.get(r.folderId())), r.classId(), r.classTitle(), r.keepMonths(), r.note())).toList();
    }

    @Transactional
    public int create(Draft draft, int principalId) {
        // Serialise rule changes with folder moves, restores, class changes, and folder purges (issue 186).
        folderClassLock.exclusive();
        MapSqlParameterSource values = checked(draft, principalId);
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO retention_rule (title, folder_id, class_id, keep_months, note, created_at, created_by)
                VALUES (:title, :folderId, :classId, :keepMonths, :note, :now, :principalId)""", values, key, new String[]{"id"});
        int id = Objects.requireNonNull(key.getKey()).intValue();
        actionHistoryService.saveActionHistory(EntityEnum.RetentionRule, id, ActionEnum.CREATE, principalId,
                "CREATE RETENTION_RULE", "CREATE retention rule id=" + id + ": " + said(values));
        return id;
    }

    @Transactional
    public void update(int id, Draft draft, int principalId) {
        folderClassLock.exclusive();
        Rule before = one(id);
        MapSqlParameterSource values = checked(draft, principalId).addValue("id", id);
        jdbc.update("""
                UPDATE retention_rule SET title = :title, folder_id = :folderId, class_id = :classId, keep_months = :keepMonths,
                                          note = :note, updated_at = :now, updated_by = :principalId
                WHERE id = :id""", values);
        actionHistoryService.saveActionHistory(EntityEnum.RetentionRule, id, ActionEnum.UPDATE_VALUES, principalId,
                "UPDATE RETENTION_RULE", "UPDATE retention rule id=" + id + " from " + said(before) + " to " + said(values));
    }

    @Transactional
    public void delete(int id, int principalId) {
        folderClassLock.exclusive();
        Rule before = one(id);
        jdbc.update("DELETE FROM retention_rule WHERE id = :id", Map.of("id", id));
        actionHistoryService.saveActionHistory(EntityEnum.RetentionRule, id, ActionEnum.DELETE, principalId,
                "DELETE RETENTION_RULE", "DELETE retention rule id=" + id + ": " + said(before));
    }

    private MapSqlParameterSource checked(Draft draft, int principalId) {
        String title = RetentionTargets.required(draft.title(), TITLE_LENGTH, "retention.invalid.title");
        String note = RetentionTargets.optional(draft.note(), NOTE_LENGTH, "retention.invalid.note");
        if (draft.folderId() == null && draft.classId() == null) {
            throw new InvalidDataException("a retention rule covers a folder, a folder class or both", "retention.invalid.covers");
        }
        long months = draft.amount() == null || draft.unit() == null ? 0 : (long) draft.amount() * draft.unit().months;
        if (months < 1 || months > MOST_MONTHS) {
            throw new InvalidDataException("a retention rule keeps for 1 to " + MOST_MONTHS + " months", "retention.invalid.months");
        }
        if (draft.folderId() != null) {
            targets.requireFolder(draft.folderId(), principalId);
        }
        if (draft.classId() != null && !Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM folder_class WHERE id = :id)", Map.of("id", draft.classId()), Boolean.class))) {
            throw new InvalidDataException("folder class id=" + draft.classId() + " does not exist", "folderClass.notFound");
        }
        return new MapSqlParameterSource().addValue("title", title).addValue("note", note, Types.VARCHAR)
                .addValue("folderId", draft.folderId(), Types.INTEGER).addValue("classId", draft.classId(), Types.INTEGER)
                .addValue("keepMonths", (int) months).addValue("now", Timestamp.from(Instant.now(clock)))
                .addValue("principalId", principalId);
    }

    private static String said(Rule rule) {
        return said(rule.title(), rule.folderId(), rule.classId(), rule.keepMonths());
    }

    private static String said(MapSqlParameterSource values) {
        return said(values.getValue("title"), values.getValue("folderId"), values.getValue("classId"), values.getValue("keepMonths"));
    }

    private static String said(Object title, Object folderId, Object classId, Object months) {
        return title + ", " + months + " month(s)" + (folderId == null ? "" : ", folder id=" + folderId)
                + (classId == null ? "" : ", class id=" + classId);
    }
}

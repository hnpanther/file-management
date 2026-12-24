package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.audit.domain.ActionEnum;
import com.hnp.filemanagement.audit.domain.ActionHistoryService;
import com.hnp.filemanagement.audit.domain.EntityEnum;
import com.hnp.filemanagement.file.domain.FileHistoryService;
import com.hnp.filemanagement.file.domain.FileLockedException;
import com.hnp.filemanagement.file.domain.FileService;
import com.hnp.filemanagement.folder.domain.Bin;
import com.hnp.filemanagement.folder.domain.Folder;
import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.folder.domain.ReadScopeSql;
import com.hnp.filemanagement.folder.persistence.FolderRepository;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The disposal list (roadmap 13.5): the files a retention rule covers whose time is up - every revision's, by the longest
 * rule over them - and that no hold names. Nothing is deleted because its time is up: a person looks, chooses, and
 * what they choose goes to the recycle bin, as any delete does. A file no rule covers is never on it.
 *
 * <p>In the reader's folders only, as every list is; deleting asks for write access as well, file by file.
 */
@Service
public class DisposalList {

    private static final Logger logger = LoggerFactory.getLogger(DisposalList.class);

    /** The most files one request disposes of. */
    public static final int MOST_AT_ONCE = 200;

    /** A file whose time was up at {@code keptUntil}, by {@code rule}. */
    public record Due(int fileInfoId, String fileName, int folderId, String folderTitle, String rule, Instant keptUntil,
                      int revisions, long bytes) {
    }

    /** One page, those due longest first, and whether another follows. */
    public record Page(List<Due> items, boolean more) {
    }

    /** How many went to the bin, and how many did not: on hold meanwhile, checked out, no write access, gone. */
    public record Disposed(int files, int refused) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final FolderAccessService folderAccessService;
    private final FolderRepository folderRepository;
    private final FileHistoryService fileHistoryService;
    private final FileService fileService;
    private final ActionHistoryService actionHistoryService;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public DisposalList(NamedParameterJdbcTemplate jdbc, FolderAccessService folderAccessService, FolderRepository folderRepository,
                        FileHistoryService fileHistoryService, FileService fileService, ActionHistoryService actionHistoryService,
                        TransactionTemplate transactions, Clock clock) {
        this.jdbc = jdbc;
        this.folderAccessService = folderAccessService;
        this.folderRepository = folderRepository;
        this.fileHistoryService = fileHistoryService;
        this.fileService = fileService;
        this.actionHistoryService = actionHistoryService;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** Page {@code page} (from 0) of what the person may read. */
    public Page page(int principalId, int page, int size) {
        FolderReadScope scope = folderAccessService.readScope(principalId);
        if (scope.nothing()) {
            return new Page(List.of(), false);
        }
        List<Due> found = transactions.execute(status -> titled(due(scope, "true",
                ReadScopeSql.parameters(scope).addValue("limit", size + 1).addValue("offset", (long) page * size))));
        return new Page(found.subList(0, Math.min(size, found.size())), found.size() > size);
    }

    /** The statement of the list, kept to files {@code which} says. */
    private List<Due> due(FolderReadScope scope, String which, MapSqlParameterSource parameters) {
        // The folders a rule covers, each with its longest; then their files - by their own age first, so that the revisions
        // of a file younger than the rule are never read.
        String sql = ReadScopeSql.with(scope, """
                covered AS MATERIALIZED (
                    SELECT DISTINCT ON (d.id) d.id, d.path, r.keep_months, r.title
                    FROM folder d JOIN retention_rule r ON %s
                    WHERE %s AND %s
                    ORDER BY d.id, r.keep_months DESC, r.id)""".formatted(RetentionSql.coversInTree("r", "d"),
                Bin.notIn("d"), ReadScopeSql.readable(scope, "d"))) + """
                SELECT f.id, f.file_name, f.folder_id, c.title, v.until, v.revisions, v.bytes
                FROM covered c
                JOIN file_info f ON f.folder_id = c.id AND f.created_at + make_interval(months => c.keep_months) <= :now
                CROSS JOIN LATERAL (SELECT max(%s) AS until, count(*) AS revisions, coalesce(sum(w.file_size), 0) AS bytes
                                    FROM file_details w WHERE w.file_info_id = f.id) v
                WHERE v.until <= :now AND %s AND NOT %s
                ORDER BY v.until, f.id LIMIT :limit OFFSET :offset""".formatted(RetentionSql.until("w", "c.keep_months"), which,
                RetentionSql.held("f", "c.path"));
        return jdbc.query(sql, parameters.addValue("now", Timestamp.from(Instant.now(clock))), (rs, n) -> new Due(rs.getInt("id"),
                rs.getString("file_name"), rs.getInt("folder_id"), null, rs.getString("title"),
                rs.getTimestamp("until").toInstant(), rs.getInt("revisions"), rs.getLong("bytes")));
    }

    private List<Due> titled(List<Due> rows) {
        Map<Integer, Folder> folders = folderRepository.findAllById(rows.stream().map(Due::folderId).distinct().toList()).stream()
                .collect(Collectors.toMap(Folder::getId, Function.identity()));
        fileHistoryService.titlesOf(folders.values());
        return rows.stream().map(d -> new Due(d.fileInfoId(), d.fileName(), d.folderId(),
                fileHistoryService.titleOf(folders.get(d.folderId())), d.rule(), d.keptUntil(), d.revisions(), d.bytes())).toList();
    }

    /**
     * Sends the chosen files to the recycle bin - each asked again whether its time is up, and each in a transaction of
     * its own, so that one refused is not the others' failure. At most {@value #MOST_AT_ONCE} of them.
     */
    public Disposed dispose(Collection<Integer> fileInfoIds, int principalId) {
        FolderReadScope scope = folderAccessService.readScope(principalId);
        List<Integer> chosen = fileInfoIds.stream().distinct().limit(MOST_AT_ONCE).toList();
        if (chosen.isEmpty() || scope.nothing()) {
            return new Disposed(0, chosen.size());
        }
        int files = 0;
        for (Integer id : chosen) {
            try {
                files += Boolean.TRUE.equals(transactions.execute(status -> disposeOne(id, scope, principalId))) ? 1 : 0;
            } catch (AccessDeniedException | ResourceNotFoundException | DependencyResourceException | FileLockedException e) {
                logger.info("file id={} was not disposed of: {}", id, e.getMessage());
            }
        }
        return new Disposed(files, chosen.size() - files);
    }

    private boolean disposeOne(int id, FolderReadScope scope, int principalId) {
        List<Due> due = due(scope, "f.id = :id", ReadScopeSql.parameters(scope).addValue("id", id).addValue("limit", 1).addValue("offset", 0));
        if (due.isEmpty()) {
            return false;
        }
        fileService.deleteCompleteFileById(id, principalId);
        actionHistoryService.saveActionHistory(EntityEnum.FileInfo, id, ActionEnum.DELETE, principalId, "DISPOSE FILE_INFO",
                "DISPOSE of file id=" + id + ": kept until " + due.getFirst().keptUntil() + " by the rule " + due.getFirst().rule());
        return true;
    }
}

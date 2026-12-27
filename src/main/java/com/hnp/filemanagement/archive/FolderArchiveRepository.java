package com.hnp.filemanagement.archive;

import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.folder.domain.ReadScopeSql;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

/**
 * The files of a folder and of every folder below it, as an export takes them: of each file its newest revision in each
 * format - what the S3 listing shows of it ({@code S3ListingRepository}) - and only those the reader may read, asked in
 * the statement ({@link ReadScopeSql}), the files given to them one by one among them. A file the lists of the folder do not
 * show ({@code search_hidden}: a controlled document not published yet) is not in it either, and is not said to be missing
 * (issue 179).
 */
@Repository
class FolderArchiveRepository {

    /** A revision to export, and the key path of its folder. */
    record Row(String keyPath, String fileName, String extension, String storageKey, long size, Instant storedAt,
               int fileInfoId, int fileDetailsId, int version, int folderId) {
    }

    private static final String NEWEST_PER_FORMAT = """
            NOT EXISTS (SELECT 1 FROM file_details n
                        WHERE n.file_info_id = d.file_info_id AND upper(n.file_extension) = upper(d.file_extension)
                          AND (n.version > d.version OR (n.version = d.version AND n.id > d.id)))
            """;

    private final NamedParameterJdbcTemplate jdbc;

    FolderArchiveRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The files below {@code folderPath} the reader may read, {@code limit} of them at the most and in no order: the
     * caller asks for one more than it may export, so that a folder far too large costs that many rows and not its count.
     */
    List<Row> readable(String folderPath, FolderReadScope scope, int limit) {
        if (scope.nothing()) {
            return List.of();
        }
        String sql = ReadScopeSql.withFiles(scope, "") + """
                SELECT fo.key_path, fi.file_name, d.file_extension, d.storage_key, d.file_size, d.created_at,
                       fi.id AS file_id, d.id AS revision_id, d.version, fo.id AS folder_id
                FROM folder fo
                JOIN file_info fi ON fi.folder_id = fo.id
                JOIN file_details d ON d.file_info_id = fi.id
                WHERE fo.path LIKE :folderPath || '%' AND fi.search_hidden = FALSE
                """ + "AND " + ReadScopeSql.readableFile(scope, "fo", "fi") + "\nAND " + NEWEST_PER_FORMAT + "LIMIT :limit";
        return jdbc.query(sql, parameters(folderPath, scope).addValue("limit", limit), (row, n) -> new Row(
                row.getString("key_path"), row.getString("file_name"), row.getString("file_extension"),
                row.getString("storage_key"), row.getLong("file_size"), row.getTimestamp("created_at").toInstant(),
                row.getInt("file_id"), row.getInt("revision_id"), row.getInt("version"), row.getInt("folder_id")));
    }

    /** Whether a file below {@code folderPath} is left out of {@link #readable} because this reader may not read it. */
    boolean leavesOut(String folderPath, FolderReadScope scope) {
        if (scope.unrestricted()) {
            return false;
        }
        String sql = ReadScopeSql.withFiles(scope, "") + """
                SELECT EXISTS (
                    SELECT 1 FROM folder fo
                    JOIN file_info fi ON fi.folder_id = fo.id
                    WHERE fo.path LIKE :folderPath || '%' AND fi.search_hidden = FALSE
                """ + "AND NOT " + ReadScopeSql.readableFile(scope, "fo", "fi") + ")";
        return Boolean.TRUE.equals(jdbc.queryForObject(sql, parameters(folderPath, scope), Boolean.class));
    }

    private static MapSqlParameterSource parameters(String folderPath, FolderReadScope scope) {
        return ReadScopeSql.parameters(scope).addValue("folderPath", folderPath);
    }
}

package com.hnp.filemanagement.file.persistence;

import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.folder.domain.ReadScopeSql;
import com.hnp.filemanagement.form.MetadataRange;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Search by metadata (roadmap 12.2, 12.3): containment - {@code metadata @> document} - through the
 * GIN indexes of V3.10, so any part of a document may be asked for, nested parts and array members
 * included, over any number of rows. PostgreSQL only, as the application is.
 *
 * <ul>
 *   <li><b>Files by their own</b>: a file whose current document - its newest revision's - holds the
 *       one asked; one row per file.</li>
 *   <li><b>Files by their folders'</b>: a file anywhere below a folder whose document holds it -
 *       "the documents of the person whose national code is X", filed under {@code ERP/P-1234/...}.
 *       The folders found first (few, off {@code ix_folder_metadata}), then everything below each by
 *       its path's range off {@code ix_folder_path}, then their files.</li>
 *   <li><b>Folders</b> by their own.</li>
 * </ul>
 *
 * <p>Only what the reader may read, asked in the query of the grants themselves, as every list
 * filtered by folder access asks (issue 114). A page is a slice - the rows and whether there are more
 * - never a count, newest first.
 */
@Repository
public class MetadataSearchRepository {

    /** A file found, with its current revision and that revision's document. */
    public record FileHit(int fileId, String fileExternalId, String fileName, int folderId, int fileDetailsId,
                          String fileDetailsExternalId, int version, String fileExtension, String metadata) {
    }

    /** A folder found, with its document. */
    public record FolderHit(int folderId, String name, String displayName, String metadata) {
    }

    /** The newest revision of a file, of any format - the one whose document is the file's. */
    private static final String NEWEST_OF_THE_FILE = """
            NOT EXISTS (SELECT 1 FROM file_details n
                        WHERE n.file_info_id = d.file_info_id
                          AND (n.version > d.version OR (n.version = d.version AND n.id > d.id)))""";

    /**
     * Every folder below a folder whose document holds {@code :folderDocument}, itself included: by
     * the range of paths that begin with its own - a path is digits and slashes, all below {@code :} -
     * compared by the pattern operators {@code ix_folder_path} serves. The described folder must be
     * readable itself ({@code %s}): a reader of the files below a folder, granted only deeper, would
     * otherwise learn the folder's document one guessed value at a time.
     */
    private static final String BELOW_DESCRIBED_FOLDERS = """
            SELECT below.id FROM folder described
            JOIN folder below ON below.path ~>=~ described.path AND below.path ~<~ (described.path || ':')
            WHERE %s
              AND %s""";

    private final NamedParameterJdbcTemplate jdbc;

    public MetadataSearchRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Files whose current document holds {@code document} and/or that lie below a folder whose
     * document holds {@code folderDocument} - each a compact JSON object, at least one given.
     *
     * @return up to {@code size + 1} rows: the page, and one more if there is a next
     */
    public List<FileHit> files(String document, String folderDocument, FolderReadScope scope, int page, int size) {
        return files(new Asked(document, List.of()), new Asked(folderDocument, List.of()), scope, page, size);
    }

    /**
     * What is asked of a document: to hold another, to have keys within ranges, or both.
     *
     * @param holds a compact JSON object, or null
     */
    public record Asked(String holds, List<MetadataRange> ranges) {

        public static final Asked NOTHING = new Asked(null, List.of());

        boolean nothing() {
            return holds == null && ranges.isEmpty();
        }
    }

    /** {@link #files(String, String, FolderReadScope, int, int)}, by ranges too; one of the two asks something. */
    public List<FileHit> files(Asked asked, Asked ofFolder, FolderReadScope scope, int page, int size) {
        if (scope.nothing()) {
            return List.of();
        }
        MapSqlParameterSource parameters = scoped(scope)
                .addValue("document", asked.holds())
                .addValue("folderDocument", ofFolder.holds())
                .addValue("limit", size + 1)
                .addValue("offset", (long) page * size);
        MetadataRange.parameters(asked.ranges(), "r", parameters);
        MetadataRange.parameters(ofFolder.ranges(), "fr", parameters);
        return jdbc.query(filesSql(asked, ofFolder, scope), parameters, MetadataSearchRepository::fileHit);
    }

    /** The statement {@link #files} runs - for a test to plan. */
    static String filesSql(boolean byDocument, boolean byFolderDocument, FolderReadScope scope) {
        return filesSql(new Asked(byDocument ? "{}" : null, List.of()), new Asked(byFolderDocument ? "{}" : null, List.of()), scope);
    }

    static String filesSql(Asked asked, Asked ofFolder, FolderReadScope scope) {
        if (asked.nothing() && ofFolder.nothing()) {
            throw new IllegalArgumentException("a search asks for a document");
        }
        StringBuilder sql = new StringBuilder(granted(scope)).append("""
                SELECT fi.id AS file_id, fi.external_id AS file_external_id, fi.file_name, fi.folder_id,
                       d.id AS file_details_id, d.external_id AS file_details_external_id, d.version, d.file_extension,
                       d.metadata::text AS metadata
                FROM file_details d
                JOIN file_info fi ON fi.id = d.file_info_id
                JOIN folder fo ON fo.id = fi.folder_id
                WHERE
                """).append(NEWEST_OF_THE_FILE);
        if (asked.holds() != null) {
            sql.append("\n  AND d.metadata @> CAST(:document AS jsonb)");
        }
        MetadataRange.conditions(asked.ranges(), MetadataRange.Of.FILE, "d.id", "r").forEach(each -> sql.append("\n  AND ").append(each));
        if (!ofFolder.nothing()) {
            List<String> described = new ArrayList<>(MetadataRange.conditions(ofFolder.ranges(), MetadataRange.Of.FOLDER,
                    "described.id", "fr"));
            if (ofFolder.holds() != null) {
                described.addFirst("described.metadata @> CAST(:folderDocument AS jsonb)");
            }
            if (!ofFolder.ranges().isEmpty()) {
                described.add(readable(scope, "described"));
                sql.append("\n  AND ").append(MetadataRange.below("fi.folder_id", described));
            } else {
                sql.append("\n  AND fi.folder_id IN (").append(BELOW_DESCRIBED_FOLDERS.formatted(String.join("\n  AND ", described),
                        readable(scope, "described"))).append(")");
            }
        }
        sql.append("\n  AND ").append(readable(scope, "fo")).append("""

                ORDER BY fi.id DESC
                LIMIT :limit OFFSET :offset""");
        return sql.toString();
    }

    /**
     * Folders whose document holds {@code document}, a compact JSON object.
     *
     * @return up to {@code size + 1} rows: the page, and one more if there is a next
     */
    public List<FolderHit> folders(String document, FolderReadScope scope, int page, int size) {
        return folders(new Asked(document, List.of()), scope, page, size);
    }

    public List<FolderHit> folders(Asked asked, FolderReadScope scope, int page, int size) {
        if (scope.nothing()) {
            return List.of();
        }
        MapSqlParameterSource parameters = scoped(scope)
                .addValue("document", asked.holds())
                .addValue("limit", size + 1)
                .addValue("offset", (long) page * size);
        MetadataRange.parameters(asked.ranges(), "r", parameters);
        return jdbc.query(foldersSql(asked, scope), parameters, (rs, n) -> new FolderHit(rs.getInt("id"), rs.getString("name"),
                rs.getString("display_name"), rs.getString("metadata")));
    }

    /** The statement {@link #folders} runs - for a test to plan. */
    static String foldersSql(FolderReadScope scope) {
        return foldersSql(new Asked("{}", List.of()), scope);
    }

    static String foldersSql(Asked asked, FolderReadScope scope) {
        List<String> conditions = new ArrayList<>(MetadataRange.conditions(asked.ranges(), MetadataRange.Of.FOLDER, "fo.id", "r"));
        if (asked.holds() != null) {
            conditions.addFirst("fo.metadata @> CAST(:document AS jsonb)");
        }
        return granted(scope) + """
                SELECT fo.id, fo.name, fo.display_name, fo.metadata::text AS metadata
                FROM folder fo
                WHERE %s
                  AND %s
                ORDER BY fo.id DESC
                LIMIT :limit OFFSET :offset""".formatted(String.join(" AND ", conditions), readable(scope, "fo"));
    }

    /** The reader's granted paths and classes, read once for the statement ({@link ReadScopeSql}, issue 119). */
    private static String granted(FolderReadScope scope) {
        return ReadScopeSql.granted(scope);
    }

    /** Whether the folder {@code alias} is readable in the scope - off the grants read once ({@link #granted}). */
    private static String readable(FolderReadScope scope, String alias) {
        return ReadScopeSql.readable(scope, alias);
    }

    static MapSqlParameterSource scoped(FolderReadScope scope) {
        return ReadScopeSql.parameters(scope);
    }

    private static FileHit fileHit(ResultSet rs, int rowNumber) throws SQLException {
        return new FileHit(rs.getInt("file_id"), rs.getString("file_external_id"), rs.getString("file_name"),
                rs.getInt("folder_id"), rs.getInt("file_details_id"), rs.getString("file_details_external_id"),
                rs.getInt("version"), rs.getString("file_extension"), rs.getString("metadata"));
    }
}

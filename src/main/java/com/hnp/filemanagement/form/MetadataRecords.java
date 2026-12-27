package com.hnp.filemanagement.form;

import com.hnp.filemanagement.folder.domain.FolderAccessService;
import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.folder.domain.FolderTrails;
import com.hnp.filemanagement.folder.domain.ReadScopeSql;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.metadata.FormDefect;
import com.hnp.filemanagement.shared.metadata.MetadataDocument;
import com.hnp.filemanagement.shared.metadata.MetadataRules;
import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.shared.util.SearchTerms;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The folders of a class, or the files that follow its form, by what their metadata holds: a list with the form's fields
 * as its columns, narrowed by those fields - and the list of those that do not fit the form ({@link FormDefectSql}), which
 * is how an administrator finds what S3, the network drive, a move or a form defined later left behind.
 *
 * <p>Only what the reader may read, asked in the statement. A page is a slice, newest first, never a count.
 */
@Service
public class MetadataRecords {

    public static final int PAGE_SIZE = 50;
    private static final int MAX_CONDITIONS = 10;

    /**
     * What is asked of the documents; each may be null.
     *
     * @param holds  a JSON object each holds, by containment
     * @param texts  a JSON object: a key, and a text its value holds anywhere, folded as every search is
     * @param ranges {@link MetadataRange#of}'s JSON object
     */
    public record Asked(String holds, String texts, String ranges, boolean defective) {

        public static final Asked DEFECTIVE = new Asked(null, null, null, true);

        @Override
        public String toString() {
            // What a person looks for may be personal.
            return "Asked[defective=" + defective + "]";
        }
    }

    /**
     * A folder, or a file with its newest revision.
     *
     * @param externalId a file's; null for a folder, which v1 names by its id
     * @param trail      the folders it is in, the top one first
     * @param document   its document, or null
     */
    public record Record(int id, String externalId, String name, List<String> trail, Integer version, JsonNode document,
                         List<FormDefect> defects) {

        @Override
        public String toString() {
            return "Record#" + id;
        }
    }

    public record Page(MetadataForm form, List<Record> items, int page, boolean hasNext) {
    }

    private record Row(int id, String externalId, String name, String path, Integer version, String document) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final MetadataFormRepository forms;
    private final MetadataRules metadataRules;
    private final FolderAccessService folderAccessService;
    private final FolderTrails folderTrails;

    public MetadataRecords(NamedParameterJdbcTemplate jdbc, MetadataFormRepository forms, MetadataRules metadataRules,
                           FolderAccessService folderAccessService, FolderTrails folderTrails) {
        this.jdbc = jdbc;
        this.forms = forms;
        this.metadataRules = metadataRules;
        this.folderAccessService = folderAccessService;
        this.folderTrails = folderTrails;
    }

    /** The forms there are records of: those in effect. */
    @Transactional(readOnly = true)
    public List<MetadataForm> forms() {
        return forms.all().stream().filter(MetadataForm::asks).toList();
    }

    @Transactional(readOnly = true)
    public Page page(int classId, FormTarget target, Asked asked, int page, int size, int principalId) {
        MetadataForm form = forms.one(classId, target).filter(MetadataForm::asks).orElseThrow(() -> new ResourceNotFoundException(
                "folder class id=" + classId + " has no metadata form for " + target + " in effect"));
        FolderReadScope scope = folderAccessService.readScope(principalId);
        if (scope.nothing()) {
            return new Page(form, List.of(), page, false);
        }
        MapSqlParameterSource parameters = ReadScopeSql.parameters(scope).addValue("classId", classId)
                .addValue("limit", size + 1).addValue("offset", (long) page * size);
        String sql = target == FormTarget.FOLDER ? foldersSql(form, asked, scope, parameters) : filesSql(form, asked, scope, parameters);
        List<Row> rows = jdbc.query(sql, parameters, (rs, n) -> new Row(rs.getInt("id"), rs.getString("external_id"),
                rs.getString("name"), rs.getString("path"), (Integer) rs.getObject("version"), rs.getString("metadata")));
        boolean hasNext = rows.size() > size;
        List<Row> shown = hasNext ? rows.subList(0, size) : rows;
        FolderTrails.Names names = folderTrails.of(shown.stream().map(Row::path).toList());
        return new Page(form, shown.stream().map(row -> new Record(row.id, row.externalId, row.name, above(target, names.trail(row.path)),
                row.version, row.document == null ? null : MetadataRules.treeOf(new MetadataDocument(row.document)),
                FormCheck.defectsOf(form, row.document))).toList(), page, hasNext);
    }

    /** A file's path is its folder's; a folder's is its own, and ends with its own name. */
    private static List<String> above(FormTarget target, List<String> trail) {
        return target == FormTarget.FILE || trail.isEmpty() ? trail : trail.subList(0, trail.size() - 1);
    }

    private String foldersSql(MetadataForm form, Asked asked, FolderReadScope scope, MapSqlParameterSource parameters) {
        return ReadScopeSql.granted(scope) + """
                SELECT f.id, CAST(NULL AS text) AS external_id, f.display_name AS name, f.path, CAST(NULL AS integer) AS version, f.metadata
                FROM folder f
                WHERE f.class_id = :classId AND %s%s
                ORDER BY f.id DESC
                LIMIT :limit OFFSET :offset""".formatted(ReadScopeSql.readable(scope, "f"),
                conditions(form, asked, MetadataRange.Of.FOLDER, "f.id", "f.metadata", parameters));
    }

    /**
     * The files that follow the form: in a folder below one of the class - {@code class_path} names it - with no class
     * nearer that has a form for files, a "no form" among them.
     */
    private String filesSql(MetadataForm form, Asked asked, FolderReadScope scope, MapSqlParameterSource parameters) {
        String nearer = forms.all().stream()
                .filter(each -> each.target() == FormTarget.FILE && each.mode() != FormMode.OFF && each.classId() != form.classId())
                .map(each -> String.valueOf(each.classId())).collect(Collectors.joining("|"));
        // The class's last place on the path is its nearest; what stands after it is nearer still. Numbers all of them.
        String covered = "covered AS MATERIALIZED (SELECT f.id, f.path, f.class_path FROM folder f WHERE f.class_path LIKE '%/"
                + form.classId() + "/%'" + (nearer.isEmpty() ? "" : " AND regexp_replace(f.class_path, '^.*/" + form.classId()
                + "/', '/') !~ '/(" + nearer + ")/'") + ")";
        return ReadScopeSql.withFiles(scope, covered) + """
                SELECT fi.id, fi.external_id, fi.file_name AS name, c.path, d.version, d.metadata
                FROM covered c
                JOIN file_info fi ON fi.folder_id = c.id
                JOIN file_details d ON d.file_info_id = fi.id
                WHERE NOT EXISTS (SELECT 1 FROM file_details n
                                  WHERE n.file_info_id = d.file_info_id
                                    AND (n.version > d.version OR (n.version = d.version AND n.id > d.id)))
                  AND %s%s
                ORDER BY fi.id DESC
                LIMIT :limit OFFSET :offset""".formatted(ReadScopeSql.readableFile(scope, "c", "fi"),
                conditions(form, asked, MetadataRange.Of.FILE, "d.id", "d.metadata", parameters));
    }

    private String conditions(MetadataForm form, Asked asked, MetadataRange.Of of, String owner, String column,
                              MapSqlParameterSource parameters) {
        List<String> conditions = new ArrayList<>();
        metadataRules.parse(asked.holds()).ifPresent(document -> {
            conditions.add(column + " @> CAST(:holds AS jsonb)");
            parameters.addValue("holds", document.json());
        });
        List<MetadataRange> ranges = MetadataRange.of(metadataRules.parse(asked.ranges()));
        conditions.addAll(MetadataRange.conditions(ranges, of, owner, "r"));
        MetadataRange.parameters(ranges, "r", parameters);
        metadataRules.parse(asked.texts()).ifPresent(document -> {
            var texts = MetadataRules.treeOf(document).properties();
            if (texts.size() > MAX_CONDITIONS) {
                throw new InvalidDataException("a search asks at most " + MAX_CONDITIONS + " texts", "metadata.range.tooMany", MAX_CONDITIONS);
            }
            int i = 0;
            for (var text : texts) {
                String term = SearchKey.forSearch(text.getValue().isString() ? text.getValue().stringValue() : "");
                if (!term.isEmpty()) {
                    conditions.add("metadata_fold(" + column + " ->> :tk" + i + ") LIKE '%' || :tv" + i + " || '%' ESCAPE '\\'");
                    parameters.addValue("tk" + i, text.getKey()).addValue("tv" + i, SearchTerms.escapeLike(term));
                    i++;
                }
            }
        });
        if (asked.defective()) {
            conditions.add(FormDefectSql.defective(form, column, parameters));
        }
        return conditions.stream().map(each -> "\n  AND " + each).collect(Collectors.joining());
    }
}

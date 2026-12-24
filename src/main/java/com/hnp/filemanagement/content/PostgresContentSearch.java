package com.hnp.filemanagement.content;

import com.hnp.filemanagement.content.ContentSearchSql.Path;
import com.hnp.filemanagement.content.ContentSearchSql.Plan;
import com.hnp.filemanagement.folder.domain.FolderReadScope;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * {@link ContentSearch} in PostgreSQL (roadmap 11, 11.7, 12.8): the words asked of
 * {@code file_content_page.search_vector} through its GIN index and of the files' names through theirs;
 * the folder, metadata, kind and date asked of {@code file_details}, {@code file_info} and {@code folder}
 * through their own indexes; and in the same statement only what the reader may read - the reader's granted
 * paths read once ({@code granted}), tested on each result's folder, as every list filtered by folder access
 * asks (issue 114). Folder access is taken from where the file is now: a file moved into a folder the reader
 * cannot read stops being found at once.
 *
 * <p><b>The shape of the search chooses the path</b> ({@link ContentSearchSql} holds the statements), each
 * measured at 100,000 pages and 10,000 files ({@code ContentSearchScaleTest}, {@code AdvancedSearchScaleTest}).
 * A word is <em>common</em> when more than {@link #MOST_PAGES_RANKED} pages, or names, hold it:
 *
 * <table>
 *   <tr><th>The words</th><th>The rest</th><th>Order</th><th>Path</th></tr>
 *   <tr><td>none</td><td>anything</td><td>any</td><td>{@link Path#FILES_ONLY}</td></tr>
 *   <tr><td>one or more not common</td><td>anything</td><td>any</td><td>{@link Path#WORDS_FIRST}: those looked up,
 *       the common ones asked of each file they leave</td></tr>
 *   <tr><td>all common, seldom together</td><td>anything</td><td>any</td><td>{@link Path#WORDS_FIRST}, every one looked up</td></tr>
 *   <tr><td>all common</td><td>at most {@link #MOST_FILES_FIRST} files</td><td>best match</td><td>{@link Path#FILES_FIRST}</td></tr>
 *   <tr><td>all common</td><td>more, or nothing asked</td><td>best match</td><td>{@link Path#NEWEST_PAGES}: ranked among
 *       the newest {@link #MOST_PAGES_RANKED} pages, and said to be <em>limited</em></td></tr>
 *   <tr><td>all common</td><td>anything</td><td>any other</td><td>{@link Path#IN_ORDER}: nothing ranked, nothing left out</td></tr>
 * </table>
 */
@Repository
public class PostgresContentSearch implements ContentSearch {

    /**
     * The most pages a search ranks, and what makes a word common - measured 2026-10-08, every one of
     * 100,000 pages ranked took a second, and the time grows with the archive; this bound keeps a search
     * at a fraction of that whatever its size.
     */
    public static final int MOST_PAGES_RANKED = 20_000;

    /**
     * The most revisions the rest of a search may leave for their pages to be read one revision at a
     * time, through the key - common words kept to a few files (a precise metadata value, one folder)
     * are answered whole that way, never bounded.
     */
    public static final int MOST_FILES_FIRST = 2_000;

    private final NamedParameterJdbcTemplate jdbc;

    public PostgresContentSearch(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Hit> search(SearchCriteria criteria, FolderReadScope scope, int page, int size) {
        if (scope.nothing() || !criteria.asksAnything()) {
            return List.of();
        }
        return search(criteria, scope, planOf(criteria, scope), page, size);
    }

    /** The search answered this way: every way that may answer it gives the same results ({@code ContentSearchPathsTest}). */
    List<Hit> search(SearchCriteria criteria, FolderReadScope scope, Plan plan, int page, int size) {
        MapSqlParameterSource parameters = ContentSearchSql.parameters(criteria, scope)
                .addValue("cap", MOST_PAGES_RANKED)
                .addValue("limit", size + 1)
                .addValue("offset", (long) page * size);
        return jdbc.query(ContentSearchSql.search(criteria, scope, plan), parameters, (rs, n) -> {
            Timestamp ts = rs.getTimestamp("created_at");
            return new Hit(
                    rs.getInt("file_details_id"), rs.getString("file_details_external_id"), rs.getInt("version"),
                    rs.getString("file_extension"), rs.getInt("file_id"), rs.getString("file_external_id"),
                    rs.getString("file_name"), rs.getInt("last_version"), rs.getInt("folder_id"), rs.getString("folder_name"),
                    rs.getString("folder_path"), rs.getDouble("rank"), rs.getBoolean("name_matched"), rs.getBoolean("limited"),
                    rs.getString("metadata"), ts == null ? null : ts.toInstant(), rs.getLong("file_size"),
                    rs.getString("created_by"), rs.getBoolean("public_visible"));
        });
    }

    /** The way this search is answered: a few cheap probes, each stopped at its bound. */
    Plan planOf(SearchCriteria criteria, FolderReadScope scope) {
        if (!criteria.hasText()) {
            return Plan.of(Path.FILES_ONLY);
        }
        List<Integer> units = IntStream.range(0, criteria.text().units().size()).boxed().toList();
        List<Integer> selective = units.stream()
                .filter(unit -> atMost(MOST_PAGES_RANKED, ContentSearchSql.howCommon(criteria, unit), criteria, scope)).toList();
        if (!selective.isEmpty()) {
            return new Plan(Path.WORDS_FIRST, selective);
        }
        boolean fewFiles = criteria.hasFileFilters()
                && atMost(MOST_FILES_FIRST, ContentSearchSql.howManyFiles(criteria, scope), criteria, scope);
        if (!fewFiles && units.size() > 1
                && atMost(MOST_PAGES_RANKED, ContentSearchSql.howCommonTogether(criteria), criteria, scope)) {
            // Each on many pages, seldom on one: walking the files for one that holds them all might read the archive.
            return new Plan(Path.WORDS_FIRST, units);
        }
        if (criteria.sort() != SearchCriteria.Sort.RELEVANCE) {
            return Plan.of(Path.IN_ORDER);
        }
        return Plan.of(fewFiles ? Path.FILES_FIRST : Path.NEWEST_PAGES);
    }

    /** Whether the count is at most {@code bound}: it is asked to stop one past it. */
    private boolean atMost(int bound, String count, SearchCriteria criteria, FolderReadScope scope) {
        Long found = jdbc.queryForObject(count, ContentSearchSql.parameters(criteria, scope).addValue("probe", bound + 1), Long.class);
        return found != null && found <= bound;
    }

    @Override
    public Map<Integer, Pages> pages(SearchCriteria criteria, List<Integer> fileDetailsIds, int perRevision) {
        Map<Integer, Pages> pages = new LinkedHashMap<>();
        if (fileDetailsIds.isEmpty() || !criteria.hasText()) {
            return pages;
        }
        jdbc.query(ContentSearchSql.pages(criteria), ContentSearchSql.parameters(criteria, FolderReadScope.everything())
                        .addValue("ids", fileDetailsIds).addValue("perRevision", perRevision),
                rs -> {
                    int total = rs.getInt("total");
                    pages.computeIfAbsent(rs.getInt("file_details_id"), id -> new Pages(total, new ArrayList<>())).shown()
                            .add(new Page(rs.getInt("page_number"), rs.getInt("part"), rs.getString("unit"), rs.getString("label"),
                                    rs.getString("source"), rs.getString("text")));
                });
        return pages;
    }
}

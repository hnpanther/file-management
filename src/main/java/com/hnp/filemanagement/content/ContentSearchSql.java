package com.hnp.filemanagement.content;

import com.hnp.filemanagement.form.MetadataRange;
import com.hnp.filemanagement.folder.domain.FolderReadScope;
import com.hnp.filemanagement.folder.domain.ReadScopeSql;
import com.hnp.filemanagement.shared.util.SearchTerms;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The statements of {@link PostgresContentSearch}, one for each {@link Path} a search is answered by, and
 * their parameters. In every one the reader's scope, the version and the other conditions stand
 * before any bound, and nothing a person typed is ever part of the text: it is a parameter.
 *
 * <p>A search names {@code :q<i>} (unit {@code i} as a page holds it), {@code :n<i>} (as a name does),
 * {@code :every} and {@code :any} (every unit, any unit, on one page).
 */
final class ContentSearchSql {

    /** Which way a search is answered - chosen by {@link PostgresContentSearch#planOf}. */
    enum Path {
        /** No words: the files alone, through their indexes. */
        FILES_ONLY,
        /** The files that hold the words, through the words' index; then the rest. */
        WORDS_FIRST,
        /** The few files the rest leaves, every page of each ranked. */
        FILES_FIRST,
        /** The newest files, the pages of each ranked until enough are. */
        NEWEST_PAGES,
        /** The files in the order asked, each asked for the words, until the page of results is full. */
        IN_ORDER
    }

    /**
     * A way to answer, and for {@link Path#WORDS_FIRST} the units looked up in the index; the others are asked
     * of each file those leave.
     */
    record Plan(Path path, List<Integer> lookedUp) {

        static Plan of(Path path) {
            return new Plan(path, List.of());
        }
    }

    /** What a rank is made of (see {@link #rank}): the name first, then a page that holds everything, then ts_rank below 1. */
    private static final String NAME_HOLDS_ALL = "4.0";
    private static final String PAGE_HOLDS_ALL = "2.0";
    /** {@code ts_rank}'s normalisation {@code rank / (rank + 1)}: always below 1, so no rank outweighs a tier. */
    private static final int BELOW_ONE = 32;

    private ContentSearchSql() {
    }

    // ------------------------------------------------------------------ the search

    /** The statement of a search on this plan; its parameters are {@link #parameters}, {@code :limit} and {@code :offset}, and {@code :cap}. */
    static String search(SearchCriteria criteria, FolderReadScope scope, Plan plan) {
        String limit = "\nLIMIT :limit OFFSET :offset";
        return switch (plan.path()) {
            case FILES_ONLY -> ReadScopeSql.withFiles(scope, "") + select(criteria, "0.0 AS rank, FALSE AS name_matched, FALSE AS limited")
                    + FILES + "LEFT JOIN app_user u ON u.id = d.created_by\nWHERE " + conditions(criteria, scope)
                    + "\nORDER BY " + order(criteria.sort(), "d", "fi") + limit;
            case WORDS_FIRST -> found(criteria, scope, wordsFirst(criteria, scope, plan.lookedUp()), "FALSE") + limit;
            case FILES_FIRST -> found(criteria, scope, everyPageRanked(criteria, scope, false), "FALSE") + limit;
            case NEWEST_PAGES -> found(criteria, scope, everyPageRanked(criteria, scope, true),
                    "(SELECT count(*) FROM pages_read) >= :cap") + limit;
            // The page of results is already what `found` holds.
            case IN_ORDER -> found(criteria, scope, inOrder(criteria, scope), "FALSE");
        };
    }

    private static final String FILES = """
            FROM file_details d
            JOIN file_info fi ON fi.id = d.file_info_id
            JOIN folder fo ON fo.id = fi.folder_id
            """;

    private static String select(SearchCriteria criteria, String ofTheMatch) {
        return """
                SELECT d.id AS file_details_id, d.external_id AS file_details_external_id, d.version, d.file_extension,
                       fi.id AS file_id, fi.external_id AS file_external_id, fi.file_name, fi.last_version,
                       fo.id AS folder_id, fo.display_name AS folder_name, fo.path AS folder_path,
                       %s, %s AS metadata,
                       d.created_at, d.file_size, u.username AS created_by,
                       (d.state = 0 AND fi.state = 0) AS public_visible
                """.formatted(ofTheMatch, criteria.askedKeys().isEmpty() ? "NULL" : "d.metadata::text");
    }

    /** The results of {@code ctes}, whose last is {@code found (id, rank, name_matched)}. */
    private static String found(SearchCriteria criteria, FolderReadScope scope, String ctes, String limited) {
        return ReadScopeSql.withFiles(scope, ctes) + select(criteria, "f.rank, f.name_matched, " + limited + " AS limited") + """
                FROM found f
                JOIN file_details d ON d.id = f.id
                JOIN file_info fi ON fi.id = d.file_info_id
                JOIN folder fo ON fo.id = fi.folder_id
                LEFT JOIN app_user u ON u.id = d.created_by
                ORDER BY\s""" + (criteria.sort() == SearchCriteria.Sort.RELEVANCE ? "f.rank DESC, " : "")
                + order(criteria.sort(), "d", "fi");
    }

    /**
     * The files that hold each unit looked up - on any page, or in the name - and of those the ones that hold
     * them all; then the reader's scope and the other conditions, and the units not looked up asked of each file.
     * The words' index first, materialised, so that the planner cannot start from the reader's folders and test
     * every page of their files (a rare word for a reader of half the archive: 330 ms so, a few ms through the
     * index). Each matching page is ranked as it is read, and only its file and its rank go on, never its
     * tsvector (100,000 of them sorted 90 MB on disk) - and only when the order asks for a rank.
     */
    private static String wordsFirst(SearchCriteria criteria, FolderReadScope scope, List<Integer> lookedUp) {
        boolean ranked = ranked(criteria);
        List<String> ctes = new ArrayList<>();
        for (int i : lookedUp) {
            ctes.add("""
                    pages%d AS MATERIALIZED (
                        SELECT p.file_details_id%s
                        FROM file_content_page p
                        WHERE %s)""".formatted(i, ranked ? ", " + pageRank("p") : "", holds("p", ":q" + i, criteria)));
        }
        ctes.add("holding AS MATERIALIZED (\n" + lookedUp.stream()
                .map(i -> "(SELECT file_details_id FROM pages" + i + (inNames(criteria)
                        ? " UNION SELECT d.id FROM file_details d WHERE " + named(criteria, i) : "") + ")")
                .collect(Collectors.joining("\nINTERSECT\n")) + ")");
        if (ranked) {
            ctes.add("ranks AS (SELECT file_details_id, max(rank) AS rank, bool_or(whole) AS whole FROM (\n"
                    + lookedUp.stream().map(i -> "SELECT file_details_id, rank, whole FROM pages" + i)
                    .collect(Collectors.joining(" UNION ALL ")) + ") r GROUP BY file_details_id)");
        }
        StringBuilder asked = new StringBuilder();
        for (int i = 0; i < criteria.text().units().size(); i++) {
            if (!lookedUp.contains(i)) {
                asked.append("\n  AND ").append(heldBy("d.id", i, criteria, named(criteria, i)));
            }
        }
        ctes.add("found AS MATERIALIZED (\nSELECT d.id, " + (ranked ? rank(criteria, i -> named(criteria, i), "r.whole", "r.rank") : "0.0")
                + " AS rank, " + nameHoldsAll(criteria, i -> named(criteria, i)) + " AS name_matched\n"
                + "FROM holding h\nJOIN file_details d ON d.id = h.file_details_id\nJOIN file_info fi ON fi.id = d.file_info_id\n"
                + "JOIN folder fo ON fo.id = fi.folder_id\n"
                + (ranked ? "LEFT JOIN ranks r ON r.file_details_id = d.id\n" : "")
                + "WHERE " + conditions(criteria, scope) + asked + ")");
        return String.join(",\n", ctes);
    }

    /**
     * Every page of the files the conditions leave, each file's read through the page key - behind a fence
     * (OFFSET 0), so that they are read file by file: joined as a set, the planner scanned all 100,000 pages to
     * keep 10,000 (1 s, 100 ms so). With {@code newest}, the newest files first and only until {@code :cap} pages
     * are read - walked from the files, so that only the pages taken are ranked, however the planner misjudges
     * the conditions (a kind it read as 50 files of 9,000 ranked 90,000 pages).
     */
    private static String everyPageRanked(SearchCriteria criteria, FolderReadScope scope, boolean newest) {
        String names = everyUnit(criteria, i -> named(criteria, i) + " AS n" + i, ", ");
        return """
                pages_read AS MATERIALIZED (
                    SELECT c.*, h.rank, h.whole
                    FROM (SELECT d.id, %s
                          FROM file_details d
                          JOIN file_info fi ON fi.id = d.file_info_id
                          JOIN folder fo ON fo.id = fi.folder_id
                          WHERE %s%s) c
                    LEFT JOIN LATERAL (
                        SELECT %s, %s
                        FROM file_content_page p
                        WHERE p.file_details_id = c.id%s
                        OFFSET 0) h ON TRUE
                    WHERE %s%s),
                found AS MATERIALIZED (
                    SELECT c.id, max(%s) AS rank, bool_and(%s) AS name_matched
                    FROM pages_read c
                    GROUP BY c.id)""".formatted(
                names, conditions(criteria, scope), newest ? "\nORDER BY d.id DESC" : "",
                pageRank("p"), everyUnit(criteria, i -> "bool_or(" + matches("p", ":q" + i) + ") OVER () AS h" + i, ", "),
                source(criteria, "p"),
                everyUnit(criteria, i -> "(c.n" + i + " OR h.h" + i + ")", " AND "),
                newest ? "\nORDER BY c.id DESC\nLIMIT :cap" : "",
                rank(criteria, i -> "c.n" + i, "c.whole", "c.rank"), nameHoldsAll(criteria, i -> "c.n" + i));
    }

    /**
     * The files in the order asked, each asked whether it holds every unit, only until the page of results is
     * full: for words so common that most files hold them. Nothing is ranked, no page read past the first
     * that answers, and nothing left out - the oldest first is the oldest there is.
     */
    private static String inOrder(SearchCriteria criteria, FolderReadScope scope) {
        return """
                found AS MATERIALIZED (
                    SELECT c.id, 0.0 AS rank, %s AS name_matched
                    FROM (SELECT d.id, d.created_at, d.file_size, fi.search_name, %s
                          FROM file_details d
                          JOIN file_info fi ON fi.id = d.file_info_id
                          JOIN folder fo ON fo.id = fi.folder_id
                          WHERE %s
                          ORDER BY %s
                          OFFSET 0) c
                    WHERE %s
                    ORDER BY %s
                    LIMIT :limit OFFSET :offset)""".formatted(
                nameHoldsAll(criteria, i -> "c.n" + i), everyUnit(criteria, i -> named(criteria, i) + " AS n" + i, ", "),
                conditions(criteria, scope), order(criteria.sort(), "d", "fi"),
                everyUnit(criteria, i -> heldBy("c.id", i, criteria, "c.n" + i), "\n  AND "),
                order(criteria.sort(), "c", "c"));
    }

    // ------------------------------------------------------------------ the units

    /** The order of the results; the best match first is {@link #found}'s to put before it. */
    private static String order(SearchCriteria.Sort sort, String revision, String file) {
        String newest = revision + ".created_at DESC, " + revision + ".id DESC";
        return switch (sort) {
            case RELEVANCE, NEWEST -> newest;
            case OLDEST -> revision + ".created_at ASC, " + revision + ".id ASC";
            case LARGEST -> revision + ".file_size DESC, " + revision + ".id DESC";
            case SMALLEST -> revision + ".file_size ASC, " + revision + ".id ASC";
            case NAME_ASC -> file + ".search_name ASC, " + revision + ".id DESC";
            case NAME_DESC -> file + ".search_name DESC, " + revision + ".id DESC";
        };
    }

    private static boolean ranked(SearchCriteria criteria) {
        return criteria.sort() == SearchCriteria.Sort.RELEVANCE;
    }

    private static String everyUnit(SearchCriteria criteria, IntFunction<String> part, String separator) {
        return IntStream.range(0, criteria.text().units().size()).mapToObj(part).collect(Collectors.joining(separator));
    }

    /** Whether a page holds the query named - {@code :q0}, {@code :every}, {@code :any}. */
    private static String matches(String alias, String query) {
        return alias + ".search_vector @@ to_tsquery('simple', " + query + ")";
    }

    /** {@link #matches}, on a page whose text came from where the search asks. */
    private static String holds(String alias, String query, SearchCriteria criteria) {
        return matches(alias, query) + source(criteria, alias);
    }

    /** Kept to the text a file holds, or to what OCR read, a search is of the pages alone: a name is neither. */
    private static boolean inNames(SearchCriteria criteria) {
        return criteria.source() == SearchCriteria.TextSource.ANY;
    }

    /**
     * Whether the revision's own name - with its extension - holds the unit: compared as the file list's search
     * compares it, through the same trigram index. Never, in a search kept to the pages.
     */
    private static String named(SearchCriteria criteria, int unit) {
        return inNames(criteria) ? "replace(d.search_name, ' ', '') LIKE :n" + unit + " ESCAPE '\\'" : "FALSE";
    }

    /** Whether the file holds unit {@code i}: its name ({@code named}), or the first of its pages that does, through the page key. */
    private static String heldBy(String id, int unit, SearchCriteria criteria, String named) {
        // OFFSET 0: the pages of this file, one after the other - never the hashed set of every page in the archive.
        return "(" + named + " OR EXISTS (SELECT 1 FROM file_content_page p WHERE p.file_details_id = " + id + " AND "
                + holds("p", ":q" + unit, criteria) + " OFFSET 0))";
    }

    /** A page's {@code rank}, the higher the more of the words it holds, and whether it holds them all ({@code whole}). */
    private static String pageRank(String alias) {
        return "ts_rank(" + alias + ".search_vector, to_tsquery('simple', :any), " + BELOW_ONE + ") AS rank, "
                + matches(alias, ":every") + " AS whole";
    }

    private static String nameHoldsAll(SearchCriteria criteria, IntFunction<String> named) {
        return "(" + everyUnit(criteria, named, " AND ") + ")";
    }

    /** A file whose name holds everything first; then one with a page that does; then by the best page, and by how much the name holds. */
    private static String rank(SearchCriteria criteria, IntFunction<String> named, String whole, String rank) {
        return "CASE WHEN " + nameHoldsAll(criteria, named) + " THEN " + NAME_HOLDS_ALL + " ELSE ("
                + everyUnit(criteria, i -> "CAST(" + named.apply(i) + " AS integer)", " + ") + ") * 1.0 / "
                + criteria.text().units().size() + " END"
                + " + CASE WHEN " + whole + " THEN " + PAGE_HOLDS_ALL + " ELSE 0 END + coalesce(" + rank + ", 0)";
    }

    private static String source(SearchCriteria criteria, String alias) {
        return switch (criteria.source()) {
            case ANY -> "";
            case TEXT -> "\n  AND " + alias + ".source IN ('TEXT', 'TEXT_REVERSED')";
            case OCR -> "\n  AND " + alias + ".source IN ('OCR', 'BOTH')";
        };
    }

    // ------------------------------------------------------------------ the probes

    /** How many pages, and how many names, hold unit {@code i} - the count stopped at {@code :probe}, past the bound. */
    static String howCommon(SearchCriteria criteria, int unit) {
        String pages = "SELECT count(*) FROM (SELECT 1 FROM file_content_page p WHERE " + holds("p", ":q" + unit, criteria)
                + " LIMIT :probe) c";
        if (!inNames(criteria)) {
            return pages;
        }
        return "SELECT greatest((" + pages + "), (SELECT count(*) FROM (SELECT 1 FROM file_details d WHERE "
                + named(criteria, unit) + " LIMIT :probe) c))";
    }

    /** How many pages hold every unit, the count stopped at {@code :probe}. */
    static String howCommonTogether(SearchCriteria criteria) {
        return "SELECT count(*) FROM (SELECT 1 FROM file_content_page p WHERE " + holds("p", ":every", criteria)
                + " LIMIT :probe) c";
    }

    /** How many revisions the conditions leave, the count stopped at {@code :probe}. */
    static String howManyFiles(SearchCriteria criteria, FolderReadScope scope) {
        return ReadScopeSql.withFiles(scope, "") + "SELECT count(*) FROM (SELECT 1\n" + FILES + "WHERE " + conditions(criteria, scope)
                + "\nLIMIT :probe) c";
    }

    // ------------------------------------------------------------------ the pages of what was found

    /**
     * The pages to show of the revisions {@code :ids}, at most {@code :perRevision} of each, and how many there are:
     * those that hold every unit, or where no page does, those that hold any - the most of them first. A long
     * page is kept in parts, and is one page here, by its best part. Each revision's pages through the key, fenced.
     */
    static String pages(SearchCriteria criteria) {
        String held = everyUnit(criteria, i -> "CAST(" + matches("p", ":q" + i) + " AS integer)", " + ");
        return """
                WITH parts AS MATERIALIZED (
                    SELECT d.id AS file_details_id, h.page_number, h.part, h.held
                    FROM file_details d
                    CROSS JOIN LATERAL (
                        SELECT p.page_number, p.part, %s AS held
                        FROM file_content_page p
                        WHERE p.file_details_id = d.id AND %s
                        OFFSET 0) h
                    WHERE d.id IN (:ids)),
                pages AS (
                    SELECT DISTINCT ON (file_details_id, page_number) file_details_id, page_number, part, held,
                           max(held) OVER (PARTITION BY file_details_id) AS most
                    FROM parts
                    ORDER BY file_details_id, page_number, held DESC, part),
                shown AS (
                    SELECT file_details_id, page_number, part,
                           row_number() OVER (PARTITION BY file_details_id ORDER BY held DESC, page_number) AS n,
                           count(*) OVER (PARTITION BY file_details_id) AS total
                    FROM pages
                    WHERE most < %d OR held = most)
                SELECT s.file_details_id, s.total, s.page_number, s.part, p.unit, p.label, p.source, p.text
                FROM shown s
                JOIN file_content_page p ON p.file_details_id = s.file_details_id AND p.page_number = s.page_number AND p.part = s.part
                WHERE s.n <= :perRevision
                ORDER BY s.file_details_id, s.n""".formatted(held, holds("p", ":any", criteria), criteria.text().units().size());
    }

    // ------------------------------------------------------------------ the conditions

    /**
     * Everything but the words, on {@code d}, {@code fi} and {@code fo}: the version, the reader's
     * scope, and whatever else is asked - each a condition an index serves.
     */
    static String conditions(SearchCriteria criteria, FolderReadScope scope) {
        List<String> conditions = new ArrayList<>();
        conditions.add(criteria.allVersions() ? "TRUE" : "d.version = fi.last_version");
        conditions.add("fi.search_hidden = FALSE");
        conditions.add(ReadScopeSql.readableFile(scope, "fo", "fi"));
        if (criteria.folderPath() != null) {
            // The folder and everything below it: the range of paths that begin with its own - a path is
            // digits and slashes, all below ':' - which ix_folder_path's pattern operators serve.
            conditions.add("fo.path ~>=~ :folderPath AND fo.path ~<~ :folderPathEnd");
        }
        if (criteria.nameKey() != null) {
            // The file list's search: the folded name without its spaces, through its trigram index.
            conditions.add("replace(fi.search_name, ' ', '') LIKE :namePattern ESCAPE '\\'");
        }
        for (int i = 0; i < criteria.metadata().size(); i++) {
            conditions.add(anyOf("d.metadata", "m" + i, criteria.metadata().get(i).size()));
        }
        conditions.addAll(MetadataRange.conditions(criteria.metadataRanges(), MetadataRange.Of.FILE, "d.id", "mr"));
        if (!criteria.folderMetadata().isEmpty() || !criteria.folderMetadataRanges().isEmpty()) {
            // A folder above the file holding every row, readable itself: a reader of the files below a
            // folder, granted only deeper, would otherwise learn its document one guessed value at a time.
            List<String> held = new ArrayList<>(MetadataRange.conditions(criteria.folderMetadataRanges(), MetadataRange.Of.FOLDER,
                    "described.id", "fmr"));
            for (int i = 0; i < criteria.folderMetadata().size(); i++) {
                held.add(anyOf("described.metadata", "fm" + i, criteria.folderMetadata().get(i).size()));
            }
            if (!criteria.folderMetadataRanges().isEmpty()) {
                held.add(ReadScopeSql.readable(scope, "described"));
                conditions.add(MetadataRange.below("fi.folder_id", held));
            } else {
                conditions.add("""
                    fi.folder_id IN (
                        SELECT below.id FROM folder described
                        JOIN folder below ON below.path ~>=~ described.path AND below.path ~<~ (described.path || ':')
                        WHERE %s
                          AND %s)""".formatted(String.join(" AND ", held), ReadScopeSql.readable(scope, "described")));
            }
        }
        if (!criteria.extensions().isEmpty()) {
            conditions.add("lower(d.file_extension) IN (:extensions)");
        }
        if (criteria.from() != null) {
            conditions.add("d.created_at >= :from");
        }
        if (criteria.until() != null) {
            conditions.add("d.created_at < :until");
        }
        if (criteria.uploaderPattern() != null) {
            conditions.add("""
                    d.created_by IN (
                        SELECT u.id FROM app_user u
                        WHERE upper(u.username) LIKE :uploaderPattern ESCAPE '\\'
                           OR upper(coalesce(u.first_name, '') || ' ' || coalesce(u.last_name, '')) LIKE :uploaderPattern ESCAPE '\\')""");
        }
        if (criteria.minSizeBytes() != null) {
            conditions.add("d.file_size >= :minSize");
        }
        if (criteria.maxSizeBytes() != null) {
            conditions.add("d.file_size <= :maxSize");
        }
        if (criteria.visibility() == SearchCriteria.Visibility.PUBLIC) {
            conditions.add("d.state = 0 AND fi.state = 0");
        } else if (criteria.visibility() == SearchCriteria.Visibility.PRIVATE) {
            conditions.add("NOT (d.state = 0 AND fi.state = 0)");
        }
        if (!criteria.hasText() && criteria.source() != SearchCriteria.TextSource.ANY) {
            conditions.add("EXISTS (SELECT 1 FROM file_content_page sp WHERE sp.file_details_id = d.id"
                    + source(criteria, "sp") + ")");
        }
        return String.join("\n  AND ", conditions);
    }

    /** {@code (column @> :p_0 OR column @> :p_1 ...)} - containment through the column's GIN index. */
    private static String anyOf(String column, String prefix, int alternatives) {
        List<String> tests = new ArrayList<>();
        for (int j = 0; j < alternatives; j++) {
            tests.add(column + " @> CAST(:" + prefix + "_" + j + " AS jsonb)");
        }
        return "(" + String.join(" OR ", tests) + ")";
    }

    /** Every parameter the criteria's conditions name. */
    static MapSqlParameterSource parameters(SearchCriteria criteria, FolderReadScope scope) {
        MapSqlParameterSource parameters = ReadScopeSql.parameters(scope);
        if (criteria.hasText()) {
            ContentQuery text = criteria.text();
            parameters.addValue("every", text.everyUnit()).addValue("any", text.anyUnit());
            for (int i = 0; i < text.units().size(); i++) {
                parameters.addValue("q" + i, text.units().get(i).tsquery())
                        .addValue("n" + i, "%" + SearchTerms.escapeLike(text.units().get(i).nameKey()) + "%");
            }
        }
        if (criteria.folderPath() != null) {
            parameters.addValue("folderPath", criteria.folderPath()).addValue("folderPathEnd", criteria.folderPath() + ":");
        }
        if (criteria.nameKey() != null) {
            parameters.addValue("namePattern", "%" + criteria.nameKey() + "%");
        }
        for (int i = 0; i < criteria.metadata().size(); i++) {
            List<String> alternatives = criteria.metadata().get(i);
            for (int j = 0; j < alternatives.size(); j++) {
                parameters.addValue("m" + i + "_" + j, alternatives.get(j));
            }
        }
        for (int i = 0; i < criteria.folderMetadata().size(); i++) {
            List<String> alternatives = criteria.folderMetadata().get(i);
            for (int j = 0; j < alternatives.size(); j++) {
                parameters.addValue("fm" + i + "_" + j, alternatives.get(j));
            }
        }
        MetadataRange.parameters(criteria.metadataRanges(), "mr", parameters);
        MetadataRange.parameters(criteria.folderMetadataRanges(), "fmr", parameters);
        if (!criteria.extensions().isEmpty()) {
            parameters.addValue("extensions", criteria.extensions());
        }
        if (criteria.from() != null) {
            parameters.addValue("from", Timestamp.from(criteria.from()));
        }
        if (criteria.until() != null) {
            parameters.addValue("until", Timestamp.from(criteria.until()));
        }
        if (criteria.uploaderPattern() != null) {
            parameters.addValue("uploaderPattern", "%" + criteria.uploaderPattern() + "%");
        }
        if (criteria.minSizeBytes() != null) {
            parameters.addValue("minSize", criteria.minSizeBytes());
        }
        if (criteria.maxSizeBytes() != null) {
            parameters.addValue("maxSize", criteria.maxSizeBytes());
        }
        return parameters;
    }
}

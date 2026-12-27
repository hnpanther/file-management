package com.hnp.filemanagement.form;

import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.metadata.MetadataDocument;
import com.hnp.filemanagement.shared.metadata.MetadataRules;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A key of a document asked to lie between two numbers or two days, either end left open and both included: contracts
 * that end in the next two months, amounts above a thousand. Asked of the number and date columns that V3.44's triggers
 * keep, by their indexes; the key is one at the top of the document.
 *
 * @param from the smallest, a {@link BigDecimal} or a {@link LocalDate}, or null
 * @param to   the largest, of the same kind, or null
 */
public record MetadataRange(String key, Object from, Object to) {

    /** Each is a condition of the query. */
    public static final int MAX = 10;

    /** The derived columns of one kind of document. */
    public enum Of {
        FILE("file_metadata_value", "file_details_id"), FOLDER("folder_metadata_value", "folder_id");

        private final String table;
        private final String owner;

        Of(String table, String owner) {
            this.table = table;
            this.owner = owner;
        }
    }

    /**
     * What a client sends: {@code {"end_date": {"from": "2026-12-26", "to": "2027-02-26"}, "amount": {"from": 1000}}} - a
     * number, or a day in either calendar ({@link FieldValues}).
     */
    public static List<MetadataRange> of(Optional<MetadataDocument> asked) {
        if (asked.isEmpty()) {
            return List.of();
        }
        JsonNode tree = MetadataRules.treeOf(asked.get());
        if (tree.size() > MAX) {
            throw new InvalidDataException("a search asks at most " + MAX + " ranges", "metadata.range.tooMany", MAX);
        }
        List<MetadataRange> ranges = new ArrayList<>();
        for (var entry : tree.properties()) {
            JsonNode ends = entry.getValue();
            if (!ends.isObject() || ends.properties().stream().anyMatch(end -> !end.getKey().equals("from") && !end.getKey().equals("to"))) {
                throw invalid(entry.getKey());
            }
            Object from = end(entry.getKey(), ends.get("from"));
            Object to = end(entry.getKey(), ends.get("to"));
            if (from == null && to == null || from != null && to != null
                    && (from.getClass() != to.getClass() || order(from, to) > 0)) {
                throw invalid(entry.getKey());
            }
            ranges.add(new MetadataRange(entry.getKey(), from, to));
        }
        return ranges;
    }

    private static Object end(String key, JsonNode end) {
        if (end == null || end.isNull() || end.isString() && end.stringValue().isBlank()) {
            return null;
        }
        if (end.isNumber()) {
            return end.decimalValue();
        }
        if (end.isString()) {
            Optional<LocalDate> date = FieldValues.date(end.stringValue());
            return date.isPresent() ? date.get() : FieldValues.number(end.stringValue()).orElseThrow(() -> invalid(key));
        }
        throw invalid(key);
    }

    private static int order(Object from, Object to) {
        return from instanceof LocalDate day ? day.compareTo((LocalDate) to) : ((BigDecimal) from).compareTo((BigDecimal) to);
    }

    /** The key is the client's own word and is said back; the ends are not. */
    private static InvalidDataException invalid(String key) {
        return new InvalidDataException("the range of '" + key + "' is not {\"from\": ..., \"to\": ...} of two numbers or two days in order",
                "metadata.range.invalid", key);
    }

    /** The conditions of several, on the column that names the document's owner; their parameters begin with {@code prefix}. */
    public static List<String> conditions(List<MetadataRange> ranges, Of of, String owner, String prefix) {
        List<String> conditions = new ArrayList<>();
        for (int i = 0; i < ranges.size(); i++) {
            MetadataRange range = ranges.get(i);
            String column = range.from instanceof LocalDate || range.to instanceof LocalDate ? "v.date_value" : "v.number_value";
            String name = prefix + i;
            conditions.add(owner + " IN (SELECT v." + of.owner + " FROM " + of.table + " v WHERE v.field_key = :" + name + "k"
                    + (range.from == null ? "" : " AND " + column + " >= :" + name + "f")
                    + (range.to == null ? "" : " AND " + column + " <= :" + name + "t") + ")");
        }
        return conditions;
    }

    /**
     * That {@code folder} - a file's folder - is one the conditions describe, or below it; {@code described} is the
     * folder with the document. Found once, as an array: as an {@code IN} the planner took the folders below the
     * described ones for far more than they are, and answered it anew along the files - a minute over 100,000 of them.
     */
    public static String below(String folder, List<String> described) {
        return folder + """
                 = ANY (ARRAY(
                    SELECT below.id FROM (SELECT described.path FROM folder described WHERE %s OFFSET 0) top
                    CROSS JOIN LATERAL (SELECT b.id FROM folder b
                                        WHERE b.path ~>=~ top.path AND b.path ~<~ (top.path || ':') OFFSET 0) below))"""
                .formatted(String.join(" AND ", described));
    }

    /** The parameters {@link #conditions} names. */
    public static void parameters(List<MetadataRange> ranges, String prefix, MapSqlParameterSource parameters) {
        for (int i = 0; i < ranges.size(); i++) {
            MetadataRange range = ranges.get(i);
            parameters.addValue(prefix + i + "k", range.key);
            if (range.from != null) {
                parameters.addValue(prefix + i + "f", range.from);
            }
            if (range.to != null) {
                parameters.addValue(prefix + i + "t", range.to);
            }
        }
    }

    @Override
    public String toString() {
        // Never the ends: they are what somebody looks for.
        return "MetadataRange[" + key + "]";
    }
}

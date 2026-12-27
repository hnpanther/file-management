package com.hnp.filemanagement.form;

import com.hnp.filemanagement.form.MetadataForm.Field;
import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The rules said twice - once in Java, for a document being written, once in SQL, for all of those stored - are the same
 * rules: every value against every kind of field, both ways. And what V3.44's functions keep is what Java reads.
 */
@ServiceIntegrationTest
class FormDefectSqlTest extends DatabaseSupport {

    private static final List<String> VALUES = List.of("null", "\"\"", "\"  \\t\"", "\"\\u00a0\"", "\"a\"", "\"C-12\"", "\"C-1\\n\"", "\"xC-12\"",
            "\"C-۱۲\"", "\"جاری\"", "\"پایان یافته\"", "\"جاري\"", "\"😀😀😀\"", "0", "-1", "12", "2000000", "2000000.01", "1e3", "1e40", "0.1",
            "\"12\"", "\"-1\"", "\"+1\"", "\"1.\"", "\".5\"", "\"1.50\"", "\"1e3\"", "\"12 \"", "\"99999999999999999999999999999999\"",
            "\"2026-12-26\"", "\"2025-12-31\"", "\"2030-12-31\"", "\"2031-01-01\"", "\"2026-02-30\"", "\"2026-2-3\"", "\"0000-01-01\"",
            "\"9999-12-31\"", "\"2028-02-29\"", "\"2026-02-29\"", "\"2026-12-26T00:00\"", "true", "false", "\"true\"", "\"True\"", "[]", "[1]",
            "{}", "{\"a\":1}", "\"" + "x".repeat(11) + "\"");

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @Test
    @DisplayName("Java and SQL find the same documents at fault, for every kind of field and every kind of value")
    void theSameRules() {
        List<Field> fields = new ArrayList<>(FormCheckTest.FIELDS);
        fields.add(new Field("plain", "متن", FieldType.TEXT, false, null, null, null, null));
        fields.add(new Field("plain", "متن", FieldType.TEXT, true, "[\\w\\s.-]*|\\S".replace("|\\S", ""), null, null, null));
        fields.add(new Field("any", "عدد", FieldType.NUMBER, true, null, null, null, null));
        fields.add(new Field("day", "روز", FieldType.DATE, false, null, null, null, null));
        List<String> disagreements = new ArrayList<>();
        int compared = 0;
        for (Field field : fields) {
            MetadataForm form = new MetadataForm(1, "c", "c", FormTarget.FILE, FormMode.WARN, List.of(field));
            for (String value : VALUES) {
                compared += compare(form, "{\"" + field.key() + "\":" + value + "}", disagreements);
            }
            compared += compare(form, "{\"other\":1}", disagreements);
            compared += compare(form, null, disagreements);
        }
        assertThat(disagreements).isEmpty();
        assertThat(compared).isGreaterThan(400);
    }

    private int compare(MetadataForm form, String document, List<String> disagreements) {
        String stored = document == null ? null : jdbc.queryForObject("SELECT CAST(:d AS jsonb)::text",
                new MapSqlParameterSource("d", document), String.class);
        MapSqlParameterSource parameters = new MapSqlParameterSource("d", stored);
        boolean sql = Boolean.TRUE.equals(jdbc.queryForObject("SELECT " + FormDefectSql.defective(form, "t.metadata", parameters)
                + " FROM (SELECT CAST(:d AS jsonb) AS metadata) t", parameters, Boolean.class));
        boolean java = !FormCheck.defectsOf(form, stored).isEmpty();
        if (sql != java) {
            disagreements.add(form.fields().getFirst() + " of " + stored + ": java " + java + ", sql " + sql);
        }
        return 1;
    }

    @Test
    @DisplayName("the range columns hold a number and a date wherever Java reads one, and nothing else")
    void theColumns() {
        for (String value : VALUES) {
            var row = jdbc.queryForList("SELECT number_value, date_value FROM metadata_values(CAST(:d AS jsonb))",
                    new MapSqlParameterSource("d", "{\"k\":" + value + "}"));
            boolean number = !row.isEmpty() && row.getFirst().get("number_value") != null;
            boolean date = !row.isEmpty() && row.getFirst().get("date_value") != null;
            String text = value.startsWith("\"") ? value.substring(1, value.length() - 1) : null;
            assertThat(number).as("a number: " + value).isEqualTo(text == null ? value.matches("-?[0-9].*")
                    : FieldValues.numberAsStored(text).isPresent());
            assertThat(date).as("a date: " + value).isEqualTo(text != null && FieldValues.dateAsStored(text).isPresent());
        }
    }

    @Test
    @DisplayName("a stored value is folded in SQL as a search term is in Java")
    void theFold() {
        for (String text : List.of("شركت نفت", "شرکت‌ نفت ايران", "قراردادِ ۱۲٣", "Ünïcode Text", "مؤسسة", "آب و خـــاك", "خانۀ ما", "ﻻﻣﭗ")) {
            assertThat(jdbc.queryForObject("SELECT metadata_fold(:t)", new MapSqlParameterSource("t", text), String.class))
                    .as(text).isEqualTo(SearchKey.forSearch(text));
        }
    }
}

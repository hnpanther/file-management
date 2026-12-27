package com.hnp.filemanagement.form;

import com.hnp.filemanagement.form.MetadataForm.Field;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * {@link FormCheck#defectsOf} as a condition: whether a stored document has any defect against a form. A cast stands only
 * behind the test that it can be made, in a {@code CASE}, which PostgreSQL evaluates in order.
 */
final class FormDefectSql {

    private FormDefectSql() {
    }

    /** Whether {@code column} ({@code jsonb}, may be null) does not fit; its parameters are put into {@code parameters}. */
    static String defective(MetadataForm form, String column, MapSqlParameterSource parameters) {
        List<String> tests = new ArrayList<>();
        for (int i = 0; i < form.fields().size(); i++) {
            Field field = form.fields().get(i);
            String value = "(" + column + " -> :fk" + i + ")";
            String text = "(" + column + " ->> :fk" + i + ")";
            parameters.addValue("fk" + i, field.key());
            // Java's trim(): nothing but characters up to a space.
            tests.add("CASE WHEN coalesce(" + text + ", '') !~ '[^\\x01-\\x20]' THEN " + (field.required() ? "TRUE" : "FALSE")
                    + " ELSE " + wrong(field, i, value, text, parameters) + " END");
        }
        return tests.isEmpty() ? "FALSE" : "(" + String.join("\n   OR ", tests) + ")";
    }

    private static String wrong(Field field, int i, String value, String text, MapSqlParameterSource parameters) {
        String type = "jsonb_typeof(" + value + ")";
        return switch (field.type()) {
            case TEXT -> {
                List<String> tests = new ArrayList<>(List.of(type + " NOT IN ('string', 'number')"));
                if (field.min() != null) {
                    parameters.addValue("fmin" + i, Integer.valueOf(field.min()));
                    tests.add("char_length(" + text + ") < :fmin" + i);
                }
                if (field.max() != null) {
                    parameters.addValue("fmax" + i, Integer.valueOf(field.max()));
                    tests.add("char_length(" + text + ") > :fmax" + i);
                }
                if (field.pattern() != null) {
                    parameters.addValue("fp" + i, FieldPattern.of(field.pattern()).postgres());
                    tests.add(text + " !~ :fp" + i);
                }
                yield "(" + String.join(" OR ", tests) + ")";
            }
            case NUMBER -> "CASE WHEN " + type + " = 'number' OR (" + type + " = 'string' AND " + text
                    + " ~ '^-?[0-9]{1,30}(\\.[0-9]{1,15})?$') THEN "
                    + outside("CAST(" + text + " AS numeric)", i, field.min() == null ? null : new BigDecimal(field.min()),
                    field.max() == null ? null : new BigDecimal(field.max()), parameters) + " ELSE TRUE END";
            case DATE -> "CASE WHEN " + type + " = 'string' AND " + text + " ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$' AND pg_input_is_valid("
                    + text + ", 'date') THEN "
                    + outside("CAST(" + text + " AS date)", i, field.min() == null ? null : LocalDate.parse(field.min()),
                    field.max() == null ? null : LocalDate.parse(field.max()), parameters) + " ELSE TRUE END";
            case CHOICE -> {
                parameters.addValue("fo" + i, field.options());
                yield "NOT (" + type + " = 'string' AND " + text + " IN (:fo" + i + "))";
            }
            case BOOLEAN -> "NOT (" + type + " = 'boolean' OR " + type + " = 'string' AND " + text + " IN ('true', 'false'))";
        };
    }

    private static String outside(String value, int i, Object min, Object max, MapSqlParameterSource parameters) {
        List<String> tests = new ArrayList<>();
        if (min != null) {
            parameters.addValue("fmin" + i, min);
            tests.add(value + " < :fmin" + i);
        }
        if (max != null) {
            parameters.addValue("fmax" + i, max);
            tests.add(value + " > :fmax" + i);
        }
        return tests.isEmpty() ? "FALSE" : "(" + String.join(" OR ", tests) + ")";
    }
}

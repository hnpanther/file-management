package com.hnp.filemanagement.form;

import com.hnp.filemanagement.form.MetadataForm.Field;
import com.hnp.filemanagement.shared.metadata.FormDefect;
import com.hnp.filemanagement.shared.metadata.FormDefect.Problem;
import com.hnp.filemanagement.shared.metadata.MetadataDocument;
import com.hnp.filemanagement.shared.metadata.MetadataRules;
import com.hnp.filemanagement.shared.util.SearchKey;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A document against a form.
 *
 * <p><b>As it is written</b> ({@link #fit}) each field's value is put into the one form the field is stored in - a number
 * typed {@code ۱٬۵۰۰} or sent as a string is the number 1500, a Jalali day is its {@code yyyy-MM-dd}, a choice is spelled
 * as the form spells it - so one search finds it whichever way it came. What cannot be is left as it was sent, and is a
 * defect. A blank value is none.
 *
 * <p><b>As it is stored</b> ({@link #defectsOf}) it is judged as it stands. {@link FormDefectSql} asks the same of every
 * document at once, and {@code FormDefectSqlTest} holds the two equal.
 */
public final class FormCheck {

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    /** @param json the document as it is to be stored, or null for none */
    public record Fitted(String json, List<FormDefect> defects) {
    }

    private FormCheck() {
    }

    /** A document about to be stored. */
    public static Fitted fit(MetadataForm form, Optional<MetadataDocument> document) {
        ObjectNode tree = document.map(MetadataRules::treeOf).map(each -> (ObjectNode) each).orElseGet(NODES::objectNode);
        for (Field field : form.fields()) {
            JsonNode value = tree.get(field.key());
            if (value == null) {
                continue;
            }
            if (blank(value)) {
                tree.remove(field.key());
            } else {
                tree.set(field.key(), stored(field, value));
            }
        }
        return new Fitted(tree.isEmpty() ? null : MetadataRules.write(tree), defects(form, tree));
    }

    /** What is wrong with a stored document, field by field in the form's order. */
    public static List<FormDefect> defectsOf(MetadataForm form, String stored) {
        return defects(form, stored == null ? NODES.objectNode() : MetadataRules.treeOf(new MetadataDocument(stored)));
    }

    /** The keys of a document. */
    static Set<String> keysOf(MetadataDocument document) {
        Set<String> keys = new LinkedHashSet<>();
        MetadataRules.treeOf(document).properties().forEach(property -> keys.add(property.getKey()));
        return keys;
    }

    private static List<FormDefect> defects(MetadataForm form, JsonNode tree) {
        List<FormDefect> defects = new ArrayList<>();
        for (Field field : form.fields()) {
            JsonNode value = tree.get(field.key());
            if (value == null || blank(value)) {
                if (field.required()) {
                    defects.add(new FormDefect(field.key(), field.title(), Problem.REQUIRED, null));
                }
                continue;
            }
            defect(field, value).ifPresent(defects::add);
        }
        return defects;
    }

    private static Optional<FormDefect> defect(Field field, JsonNode value) {
        String text = value.isString() ? value.stringValue() : value.isNumber() ? plain(value) : null;
        return switch (field.type()) {
            case TEXT -> text == null ? wrong(field, Problem.NOT_TEXT, null) : textDefect(field, text);
            case NUMBER -> (value.isNumber() ? Optional.of(value.decimalValue())
                    : text == null ? Optional.<BigDecimal>empty() : FieldValues.numberAsStored(text))
                    .map(number -> numberDefect(field, number)).orElseGet(() -> wrong(field, Problem.NOT_NUMBER, null));
            case DATE -> (value.isString() ? FieldValues.dateAsStored(text) : Optional.<LocalDate>empty())
                    .map(date -> dateDefect(field, date)).orElseGet(() -> wrong(field, Problem.NOT_DATE, null));
            case CHOICE -> value.isString() && field.options().contains(text) ? Optional.empty()
                    : wrong(field, Problem.NOT_CHOICE, String.join("، ", field.options()));
            case BOOLEAN -> value.isBoolean() || "true".equals(text) || "false".equals(text) ? Optional.empty()
                    : wrong(field, Problem.NOT_BOOLEAN, null);
        };
    }

    private static Optional<FormDefect> textDefect(Field field, String text) {
        int length = text.codePointCount(0, text.length());
        if (field.min() != null && length < Integer.parseInt(field.min())) {
            return wrong(field, Problem.TOO_SHORT, field.min());
        }
        if (field.max() != null && length > Integer.parseInt(field.max())) {
            return wrong(field, Problem.TOO_LONG, field.max());
        }
        if (field.pattern() != null && !FieldPattern.of(field.pattern()).matches(text)) {
            return wrong(field, Problem.PATTERN, field.pattern());
        }
        return Optional.empty();
    }

    private static Optional<FormDefect> numberDefect(Field field, BigDecimal number) {
        if (field.min() != null && number.compareTo(new BigDecimal(field.min())) < 0) {
            return wrong(field, Problem.TOO_SMALL, field.min());
        }
        if (field.max() != null && number.compareTo(new BigDecimal(field.max())) > 0) {
            return wrong(field, Problem.TOO_LARGE, field.max());
        }
        return Optional.empty();
    }

    private static Optional<FormDefect> dateDefect(Field field, LocalDate date) {
        if (field.min() != null && date.isBefore(LocalDate.parse(field.min()))) {
            return wrong(field, Problem.TOO_EARLY, field.min());
        }
        if (field.max() != null && date.isAfter(LocalDate.parse(field.max()))) {
            return wrong(field, Problem.TOO_LATE, field.max());
        }
        return Optional.empty();
    }

    private static Optional<FormDefect> wrong(Field field, Problem problem, String limit) {
        return Optional.of(new FormDefect(field.key(), field.title(), problem, limit));
    }

    /** A value in the form its field is stored in, or as it is when it cannot be. */
    private static JsonNode stored(Field field, JsonNode value) {
        String text = value.isString() ? value.stringValue() : null;
        return switch (field.type()) {
            case TEXT -> value.isNumber() ? NODES.stringNode(plain(value)) : value;
            case NUMBER -> text == null ? value
                    : FieldValues.number(text).<JsonNode>map(NODES::numberNode).orElse(value);
            case DATE -> text == null ? value
                    : FieldValues.date(text).<JsonNode>map(date -> NODES.stringNode(date.toString())).orElse(value);
            case CHOICE -> text == null ? value : field.options().stream()
                    .filter(option -> SearchKey.forSearch(option).equals(SearchKey.forSearch(text))).findFirst()
                    .<JsonNode>map(NODES::stringNode).orElse(value);
            case BOOLEAN -> text == null ? value : switch (text.strip().toLowerCase(java.util.Locale.ROOT)) {
                case "true" -> NODES.booleanNode(true);
                case "false" -> NODES.booleanNode(false);
                default -> value;
            };
        };
    }

    /** Null, or a text of nothing but spaces and control characters. */
    private static boolean blank(JsonNode value) {
        return value.isNull() || value.isString() && value.stringValue().trim().isEmpty();
    }

    private static String plain(JsonNode number) {
        return number.decimalValue().toPlainString();
    }
}

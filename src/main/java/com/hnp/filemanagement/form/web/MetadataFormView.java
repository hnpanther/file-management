package com.hnp.filemanagement.form.web;

import com.hnp.filemanagement.form.FieldType;
import com.hnp.filemanagement.form.FormCheck;
import com.hnp.filemanagement.form.MetadataForm;
import com.hnp.filemanagement.form.MetadataForm.Field;
import com.hnp.filemanagement.shared.metadata.FormDefect;
import com.hnp.filemanagement.shared.metadata.MetadataView;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * A metadata form, and a document by its form, as a page shows them ({@code @metadataFormView}) and as the v1 API and
 * {@code metadataEditor} in {@code app.js} read them.
 */
@Component("metadataFormView")
public class MetadataFormView {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * A form for a client that shows its own.
     *
     * @param folderClass the class's name, {@code of} FILE or FOLDER, {@code mode} WARN or REQUIRE
     */
    public record Form(String folderClass, String title, String of, String mode, List<Field> fields) {

        static Form of(MetadataForm form) {
            return new Form(form.className(), form.classTitle(), form.target().name(), form.mode().name(), form.fields());
        }
    }

    /** A row of a document's table: a field of the form by its title, or another key by itself. */
    public record Row(String title, String key, String value, boolean structured, boolean ofForm) {

        @Override
        public String toString() {
            return "Row[" + key + "]";
        }
    }

    private final MetadataView metadataView;
    private final MessageSource messageSource;
    private final UiMessages messages;

    public MetadataFormView(MetadataView metadataView, MessageSource messageSource, UiMessages messages) {
        this.metadataView = metadataView;
        this.messageSource = messageSource;
        this.messages = messages;
    }

    /** The form as {@code metadataEditor} takes it; empty for none. */
    public String json(MetadataForm form) {
        return form == null ? "" : JSON.writeValueAsString(Form.of(form));
    }

    /** The form's fields first, those without a value too, then the document's other keys. */
    public List<Row> rows(MetadataForm form, JsonNode document) {
        List<Row> rows = new ArrayList<>();
        for (Field field : form.fields()) {
            rows.add(new Row(field.title(), field.key(), shown(field, document), false, true));
        }
        for (MetadataView.Row other : metadataView.rows(document)) {
            if (form.field(other.key()).isEmpty()) {
                rows.add(new Row(other.key(), other.key(), other.value(), other.structured(), false));
            }
        }
        return rows;
    }

    /** A field's value as a person reads it: a day in the Jalali calendar, a number by thousands; empty for none. */
    public String shown(Field field, JsonNode document) {
        JsonNode value = document == null ? null : document.get(field.key());
        if (value == null || value.isNull()) {
            return "";
        }
        String text = value.isString() ? value.stringValue() : value.isNumber() ? value.decimalValue().toPlainString() : value.toString();
        if (field.type() == FieldType.DATE) {
            try {
                return JalaliDate.written(LocalDate.parse(text));
            } catch (DateTimeException | IllegalArgumentException e) {
                return text;
            }
        }
        if (field.type() == FieldType.BOOLEAN && (text.equals("true") || text.equals("false"))) {
            return messages.get(text.equals("true") ? "metadata.form.true" : "metadata.form.false");
        }
        if (field.type() == FieldType.NUMBER && value.isNumber()) {
            int point = text.indexOf('.');
            String whole = point < 0 ? text : text.substring(0, point);
            return whole.replaceAll("(?<=\\d)(?=(\\d{3})+$)", ",") + (point < 0 ? "" : text.substring(point));
        }
        return text;
    }

    /** What is wrong with a document, a sentence each. */
    public List<String> defects(MetadataForm form, JsonNode document) {
        return sentences(FormCheck.defectsOf(form, document == null ? null : document.toString()));
    }

    public List<String> sentences(List<FormDefect> defects) {
        return defects.stream().map(defect -> messageSource.getMessage(defect.message(), LocaleContextHolder.getLocale())).toList();
    }

    /** A bound as the definition page shows it. */
    public String bound(FieldType type, String bound) {
        return bound == null || type != FieldType.DATE ? bound : JalaliDate.written(LocalDate.parse(bound));
    }
}

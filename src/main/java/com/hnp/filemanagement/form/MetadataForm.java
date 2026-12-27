package com.hnp.filemanagement.form;

import java.util.List;
import java.util.Optional;

/**
 * A folder class's metadata form: the fields a document of its files ({@link FormTarget#FILE}) or of its folders holds.
 * A key outside it is always accepted.
 */
public record MetadataForm(int classId, String className, String classTitle, FormTarget target, FormMode mode, List<Field> fields) {

    /**
     * One field.
     *
     * @param pattern what a text matches whole, or null ({@link FieldPattern})
     * @param min     the smallest number, the first day or the shortest text, or null
     * @param max     the largest number, the last day or the longest text, or null
     * @param options the choices; empty but for a {@link FieldType#CHOICE}
     */
    public record Field(String key, String title, FieldType type, boolean required, String pattern, String min, String max,
                        List<String> options) {

        public Field {
            options = options == null ? List.of() : List.copyOf(options);
        }
    }

    public MetadataForm {
        fields = List.copyOf(fields);
    }

    /** Whether it says anything of a document: not switched off, nor a "no form". */
    public boolean asks() {
        return mode == FormMode.WARN || mode == FormMode.REQUIRE;
    }

    public Optional<Field> field(String key) {
        return fields.stream().filter(field -> field.key().equals(key)).findFirst();
    }
}

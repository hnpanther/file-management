package com.hnp.filemanagement.form;

/** What a field of a metadata form holds, and what is stored for it. */
public enum FieldType {
    /** A string. */
    TEXT,
    /** A JSON number. */
    NUMBER,
    /** A string, {@code yyyy-MM-dd} - Gregorian, whatever calendar a page shows it in. */
    DATE,
    /** A string, one of the field's options. */
    CHOICE,
    /** {@code true} or {@code false}. */
    BOOLEAN
}

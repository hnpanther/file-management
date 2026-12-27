package com.hnp.filemanagement.shared.metadata;

import org.springframework.context.MessageSourceResolvable;
import com.hnp.filemanagement.shared.util.JalaliDate;
import org.springframework.context.support.DefaultMessageSourceResolvable;

import java.time.LocalDate;

/**
 * One thing in which a document does not fit its form: a field of the form, what is wrong with it, and the limit it
 * breaks. Never the value - it may be personal.
 *
 * @param key     the field's key in the document
 * @param title   what a person calls it
 * @param problem what is wrong; {@code metadata.form.defect.{problem}} says it to a person
 * @param limit   the bound, the length or the choices, or null
 */
public record FormDefect(String key, String title, Problem problem, String limit) {

    public enum Problem {
        REQUIRED("is required"),
        NOT_TEXT("must be text"),
        NOT_NUMBER("must be a number"),
        NOT_DATE("must be a date, yyyy-MM-dd"),
        NOT_BOOLEAN("must be true or false"),
        NOT_CHOICE("must be one of"),
        TOO_SHORT("is shorter than"),
        TOO_LONG("is longer than"),
        TOO_SMALL("is below"),
        TOO_LARGE("is above"),
        TOO_EARLY("is before"),
        TOO_LATE("is after"),
        PATTERN("does not match the pattern");

        private final String english;

        Problem(String english) {
            this.english = english;
        }
    }

    /** For the log and for machines. */
    public String english() {
        return key + " " + problem.english + (limit == null ? "" : " " + limit);
    }

    /** For a person, in the page's language. */
    public MessageSourceResolvable message() {
        return new DefaultMessageSourceResolvable(new String[]{"metadata.form.defect." + problem.name()},
                new Object[]{title, limit == null ? "" : problem == Problem.TOO_EARLY || problem == Problem.TOO_LATE
                        ? JalaliDate.written(LocalDate.parse(limit)) : limit});
    }
}

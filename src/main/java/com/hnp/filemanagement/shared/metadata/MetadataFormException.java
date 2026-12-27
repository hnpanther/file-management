package com.hnp.filemanagement.shared.metadata;

import com.hnp.filemanagement.shared.exception.InvalidDataException;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.context.support.DefaultMessageSourceResolvable;

import java.util.List;
import java.util.stream.Collectors;

/**
 * A document that does not fit the form of the folder class it is filed under, where the form is compulsory: a 400 that
 * names every field at fault at once, so nobody corrects them one refusal at a time.
 */
public class MetadataFormException extends InvalidDataException {

    private final transient List<FormDefect> defects;

    public MetadataFormException(String formOf, List<FormDefect> defects) {
        super("metadata does not fit the form of folder class '" + formOf + "': "
                        + defects.stream().map(FormDefect::english).collect(Collectors.joining("; ")),
                "metadata.form.refused", sentence(defects));
        this.defects = List.copyOf(defects);
    }

    public List<FormDefect> defects() {
        return defects;
    }

    /** The defects as one sentence: a message argument that is a message itself is resolved with it. */
    private static MessageSourceResolvable sentence(List<FormDefect> defects) {
        MessageSourceResolvable all = defects.getFirst().message();
        for (FormDefect defect : defects.subList(1, defects.size())) {
            all = new DefaultMessageSourceResolvable(new String[]{"metadata.form.and"}, new Object[]{all, defect.message()});
        }
        return all;
    }
}

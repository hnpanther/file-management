package com.hnp.filemanagement.doccontrol.core.domain;

import com.hnp.filemanagement.shared.util.SearchKey;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * What a search in an IMS list compares: the code and the title of a record, folded as the files' names are
 * ({@link SearchKey}), so that ی and ي, ک and ك, ۱ and 1, and a word with or without its half-space are one.
 * The entity writes {@code search_key} with its code and its title; {@code V3.34} filled the rows before it.
 */
public final class DocControlSearchKey {

    private DocControlSearchKey() {
    }

    /** The two on lines of their own: a folded term holds no line break, so nothing is found across them. */
    public static String of(String code, String title) {
        return SearchKey.forSearch(code) + "\n" + SearchKey.forSearch(title);
    }

    /** Whether a text a list shows beside the record - its unit's name, its owner's - answers the folded term. */
    public static boolean matches(String term, String text) {
        return SearchKey.forSearch(text).contains(term);
    }

    /** Of these state and type codes, those the folded term is a part of: {@code FR} finds the forms. */
    public static List<String> codes(String term, Collection<String> known) {
        return known.stream().filter(code -> code.toUpperCase(Locale.ROOT).contains(term)).sorted().toList();
    }
}

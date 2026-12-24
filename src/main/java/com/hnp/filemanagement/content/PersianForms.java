package com.hnp.filemanagement.content;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The ways Persian writes one word (roadmap 11.7, step 2), asked by the query and never stored: the text
 * keeps the words as they were read, so a rule added here holds for everything already read.
 *
 * <p>A plural's ending is written joined, after a half-space (which folding drops) or after a space:
 * {@code قراردادها}, {@code قرارداد‌ها}, {@code قرارداد ها}. And two parts of a word are written as one or
 * as two: {@code کتابخانه}, {@code کتاب خانه}. Every form is a {@link ContentQuery.Term}, any of which a page
 * may hold.
 */
final class PersianForms {

    /** The plural and the endings it goes on with; the longest first, so that each is taken whole. */
    private static final List<String> PLURAL_ENDINGS = List.of("هایی", "های", "ها");
    private static final String PLURAL = "ها";
    /** A shorter word is no plural: {@code تنها}, {@code آنها}, {@code بهای}. */
    private static final int SHORTEST_SINGULAR = 3;

    private PersianForms() {
    }

    /**
     * A word typed.
     *
     * @param folded the word, folded - its half-spaces gone
     * @param apart  its parts where a half-space was typed between them; empty when none was
     */
    record Word(String folded, List<String> apart) {
    }

    /** The words, a plural's ending typed after a space put back on its word: {@code کتاب ها} is one word. */
    static List<Word> withTheirEndings(List<Word> words) {
        List<Word> joined = new ArrayList<>();
        for (Word word : words) {
            if (!joined.isEmpty() && PLURAL_ENDINGS.contains(word.folded()) && canBeSingular(joined.getLast().folded())) {
                joined.add(new Word(joined.removeLast().folded() + word.folded(), List.of()));
            } else {
                joined.add(word);
            }
        }
        return joined;
    }

    /** The word without its plural ending, if it has one. */
    static Optional<String> singular(String word) {
        for (String ending : PLURAL_ENDINGS) {
            if (word.endsWith(ending)) {
                String singular = word.substring(0, word.length() - ending.length());
                return canBeSingular(singular) ? Optional.of(singular) : Optional.empty();
            }
        }
        return Optional.empty();
    }

    /**
     * Every form a page may hold the word in, the word itself first. A plural is asked in every plural form
     * and as its singular, whole - {@code قرارداد} for {@code قراردادها}, not {@code قراردادی}.
     *
     * @param before the word typed before it, or null
     */
    static List<ContentQuery.Term> of(Word word, String before) {
        List<ContentQuery.Term> forms = new ArrayList<>();
        Optional<String> singular = singular(word.folded());
        forms.add(new ContentQuery.Term(singular.map(s -> s + PLURAL).orElse(word.folded()), true));
        singular.ifPresent(s -> forms.add(new ContentQuery.Term(s, false)));
        if (word.apart().size() > 1) {
            forms.add(new ContentQuery.Term(String.join(" ", word.apart()), true));
        }
        if (before != null && letters(before) && letters(word.folded())) {
            forms.add(new ContentQuery.Term(before + word.folded(), true));
        }
        return forms;
    }

    private static boolean canBeSingular(String word) {
        return word.length() >= SHORTEST_SINGULAR && letters(word);
    }

    private static boolean letters(String word) {
        return word.codePoints().allMatch(Character::isLetter);
    }
}

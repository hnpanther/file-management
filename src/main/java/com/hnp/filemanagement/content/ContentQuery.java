package com.hnp.filemanagement.content;

import com.hnp.filemanagement.shared.util.SearchKey;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * What a person typed into the search box, as a search asks it (roadmap 11, 11.7): folded as the pages'
 * text is folded ({@link ContentFolding}) and cut into {@linkplain Unit units}, every one of them required
 * somewhere in the file - on any of its pages, or in its name. A word is a unit, matched as a prefix:
 * {@code کتاب} finds {@code کتاب‌ها} and {@code کتابخانه}. A part in double quotes is one unit, a phrase:
 * its words next to each other in that order, on one page.
 *
 * <p>A word is asked in the forms Persian writes it ({@link PersianForms}), any of which will do: the word
 * and its neighbour as one ({@code کتاب خانه}, {@code کتابخانه}), a word typed with the half-space as two,
 * and a plural as its singular too. A phrase is asked as it was typed: quotes are how a person asks for
 * exactly this.
 *
 * <p>The queries PostgreSQL is given are built here from folded words alone - letters and digits, each in
 * quotes - so nothing typed reaches it as syntax. A word of one character is matched whole, never as a
 * prefix: {@code و:*} would be half of every Persian page.
 *
 * @param units what is required, in the order typed
 * @param terms what to mark in a snippet ({@link Snippets})
 * @param parts the words as typed, folded - what "did you mean" corrects ({@link SpellingSuggestions})
 */
public record ContentQuery(List<Unit> units, List<Term> terms, List<Part> parts) {

    /** The longest search accepted, in characters; the rest is not read. */
    public static final int MAX_LENGTH = 200;
    /** The most words a search asks for; the rest are not asked. */
    public static final int MAX_WORDS = 12;

    private static final Pattern PHRASE = Pattern.compile("\"([^\"]*)\"");
    private static final char HALF_SPACE = '\u200c';

    /**
     * One thing required of a file.
     *
     * @param tsquery the text of a {@code to_tsquery('simple', ...)} a page holding it matches
     * @param nameKey the fragment of a name holding it, folded as names are and without spaces
     */
    public record Unit(String tsquery, String nameKey) {

        @Override
        public String toString() {
            return "Unit[" + nameKey.length() + " characters]";
        }
    }

    /**
     * What to mark in a snippet: a folded word, or several a space apart - and whether the last of them may
     * go on ({@code prefix}).
     */
    public record Term(String folded, boolean prefix) {
    }

    /** A word typed, or the words of a quoted part, folded. */
    public record Part(List<String> words, boolean quoted) {

        String text() {
            String text = String.join(" ", words);
            return quoted ? '"' + text + '"' : text;
        }
    }

    public ContentQuery {
        units = List.copyOf(units);
        terms = List.copyOf(terms);
        parts = List.copyOf(parts);
    }

    /** The query of what was typed; empty when nothing in it is a word. */
    public static Optional<ContentQuery> of(String typed) {
        if (typed == null || typed.isBlank()) {
            return Optional.empty();
        }
        String text = typed.length() > MAX_LENGTH ? typed.substring(0, MAX_LENGTH) : typed;
        Builder query = new Builder();
        Matcher phrases = PHRASE.matcher(text);
        StringBuilder rest = new StringBuilder();
        int last = 0;
        while (phrases.find()) {
            rest.append(text, last, phrases.start()).append(' ');
            last = phrases.end();
            query.phrase(phrases.group(1));
        }
        rest.append(text.substring(last).replace('"', ' '));
        query.words(rest.toString());
        return query.build();
    }

    /**
     * These words exactly - whole, in no other form, no word beginning with them: what shows that a file
     * holds the very words a suggestion offers.
     */
    static Optional<ContentQuery> exactly(List<Part> parts) {
        List<Unit> units = new ArrayList<>();
        for (Part part : parts) {
            units.add(new Unit(part.words().stream().map(word -> lexeme(word, false)).collect(Collectors.joining(" <-> ")),
                    String.join("", part.words())));
        }
        return units.isEmpty() ? Optional.empty() : Optional.of(new ContentQuery(units, List.of(), parts));
    }

    /** The query of a page that holds every unit. */
    public String everyUnit() {
        return joined(" & ");
    }

    /** The query of a page that holds any unit - what a page is ranked by: the more it holds, the higher. */
    public String anyUnit() {
        return joined(" | ");
    }

    private String joined(String operator) {
        return units.size() == 1 ? units.getFirst().tsquery()
                : units.stream().map(unit -> "(" + unit.tsquery() + ")").collect(Collectors.joining(operator));
    }

    @Override
    public String toString() {
        // Never the words: they may be personal.
        return "ContentQuery[" + units.size() + " units]";
    }

    /** The folded words of a part of the query - letters and digits only, so no quote or operator among them. */
    private static List<String> folded(String part) {
        String folded = ContentFolding.fold(part);
        return folded.isEmpty() ? List.of() : List.of(folded.split(" "));
    }

    private static String lexeme(String word, boolean prefix) {
        return "'" + word + "'" + (prefix ? ":*" : "");
    }

    /** A word of one character is matched whole. */
    private static boolean asPrefix(String word) {
        return word.codePointCount(0, word.length()) > 1;
    }

    /** Collects the units, the words asked bounded by {@link #MAX_WORDS}. */
    private static final class Builder {

        private final List<Unit> units = new ArrayList<>();
        private final Set<Term> terms = new LinkedHashSet<>();
        private final List<Part> parts = new ArrayList<>();
        private int count;

        /** A quoted part: its words one after the other, as typed. */
        void phrase(String typed) {
            List<String> words = new ArrayList<>();
            for (String word : folded(typed)) {
                if (count < MAX_WORDS) {
                    count++;
                    words.add(word);
                    terms.add(new Term(word, asPrefix(word)));
                }
            }
            if (!words.isEmpty()) {
                units.add(new Unit(words.stream().map(word -> lexeme(word, asPrefix(word))).collect(Collectors.joining(" <-> ")),
                        SearchKey.forSearch(typed)));
                parts.add(new Part(words, true));
            }
        }

        /** The rest: each word a unit, in its forms. */
        void words(String typed) {
            List<PersianForms.Word> words = new ArrayList<>();
            for (String raw : typed.split("\\s+")) {
                List<String> folded = folded(raw);
                List<String> apart = raw.indexOf(HALF_SPACE) < 0 ? List.of() : folded(raw.replace(HALF_SPACE, ' '));
                for (String word : folded) {
                    if (count < MAX_WORDS) {
                        count++;
                        words.add(new PersianForms.Word(word, folded.size() == 1 ? apart : List.of()));
                    }
                }
            }
            String before = null;
            for (PersianForms.Word word : PersianForms.withTheirEndings(words)) {
                units.add(unitOf(word, before));
                parts.add(new Part(List.of(word.folded()), false));
                before = word.folded();
            }
        }

        private Unit unitOf(PersianForms.Word word, String before) {
            List<Term> forms = PersianForms.of(word, before);
            forms = forms.stream().map(form -> asPrefix(form.folded()) ? form : new Term(form.folded(), false)).toList();
            terms.addAll(forms);
            return new Unit(forms.stream().map(Builder::tsqueryOf).collect(Collectors.joining(" | ")),
                    PersianForms.singular(word.folded()).orElse(word.folded()));
        }

        private static String tsqueryOf(Term form) {
            String[] words = form.folded().split(" ");
            if (words.length == 1) {
                return lexeme(words[0], form.prefix());
            }
            StringBuilder sequence = new StringBuilder("(");
            for (int i = 0; i < words.length; i++) {
                sequence.append(i == 0 ? "" : " <-> ").append(lexeme(words[i], form.prefix() && i == words.length - 1));
            }
            return sequence.append(')').toString();
        }

        Optional<ContentQuery> build() {
            return units.isEmpty() ? Optional.empty() : Optional.of(new ContentQuery(units, List.copyOf(terms), parts));
        }
    }
}

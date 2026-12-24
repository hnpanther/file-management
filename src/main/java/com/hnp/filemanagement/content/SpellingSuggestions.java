package com.hnp.filemanagement.content;

import com.hnp.filemanagement.folder.domain.FolderReadScope;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * "Did you mean" (roadmap 11.7, step 3): for a search that found little, the same words with those that look
 * misspelled put right from the words of the archive ({@link ContentLexicon}). It is offered, never searched unasked.
 *
 * <p><b>A suggestion tells of no document its reader may not open</b>: it is shown only when a search for its very
 * words - whole, in no other form - with everything else the person asked, finds something in their own scope.
 */
@Component
class SpellingSuggestions {

    /** A word is put right by one found in this many times more files: OCR writes a common word wrong here and there. */
    private static final int TIMES_COMMONER = 10;
    /** The ways of putting it right that are tried, the likeliest first. */
    private static final int TRIED = 3;

    private final ContentLexicon lexicon;
    private final ContentSearch search;

    SpellingSuggestions(ContentLexicon lexicon, ContentSearch search) {
        this.lexicon = lexicon;
        this.search = search;
    }

    /** What to offer instead of these words, as a person would type it; empty when nothing better is there for them. */
    Optional<String> instead(SearchCriteria criteria, FolderReadScope scope) {
        List<List<List<String>>> choices = new ArrayList<>();
        int most = 0;
        for (ContentQuery.Part part : criteria.text().parts()) {
            List<List<String>> ofPart = part.words().stream().map(this::corrections).toList();
            most = Math.max(most, ofPart.stream().mapToInt(List::size).max().orElse(0));
            choices.add(ofPart);
        }
        for (int choice = 0; choice < Math.min(most, TRIED); choice++) {
            List<ContentQuery.Part> parts = new ArrayList<>();
            for (int p = 0; p < choices.size(); p++) {
                ContentQuery.Part typed = criteria.text().parts().get(p);
                List<String> words = new ArrayList<>();
                for (int w = 0; w < typed.words().size(); w++) {
                    List<String> corrections = choices.get(p).get(w);
                    words.add(corrections.isEmpty() ? typed.words().get(w) : corrections.get(Math.min(choice, corrections.size() - 1)));
                }
                parts.add(new ContentQuery.Part(words, typed.quoted()));
            }
            Optional<ContentQuery> exactly = ContentQuery.exactly(parts);
            if (exactly.isPresent() && !search.search(criteria.withText(exactly.get()), scope, 0, 1).isEmpty()) {
                return Optional.of(String.join(" ", parts.stream().map(ContentQuery.Part::text).toList()).toLowerCase(Locale.ROOT));
            }
        }
        return Optional.empty();
    }

    /** The words this one may be a slip of: a letter or two away, and far commoner - the closest first, then the commonest. */
    private List<String> corrections(String word) {
        if (!ContentLexicon.isWord(word)) {
            return List.of();
        }
        int files = lexicon.find(word).map(ContentLexicon.Word::files).orElse(0);
        int farthest = word.length() <= 4 ? 1 : 2;
        record Correction(String word, int files, int distance) {
        }
        return lexicon.nearest(word).stream()
                .filter(near -> near.files() >= Math.min(files * TIMES_COMMONER, ContentLexicon.COUNTED_TO) && near.files() > files)
                .map(near -> new Correction(near.word(), near.files(), distance(word, near.word())))
                .filter(correction -> correction.distance() <= farthest)
                .sorted(Comparator.comparingInt(Correction::distance).thenComparing(Comparator.comparingInt(Correction::files).reversed()))
                .map(Correction::word).limit(TRIED).toList();
    }

    /** The slips between two words: a letter left out, put in, taken for another, or two changed about. */
    static int distance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int swapped = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j], d[i][j - 1]) + 1, d[i - 1][j - 1] + swapped);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }
}

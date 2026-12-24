package com.hnp.filemanagement.content;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * The words read in the archive, folded, and about how many revisions hold each ({@code content_lexicon}, roadmap
 * 11.7) - what "did you mean" looks in ({@link SpellingSuggestions}). It knows nothing of who may read what: a word
 * from here is shown to nobody before a search as that person has found it.
 */
@Repository
class ContentLexicon {

    static final int SHORTEST = 3;
    static final int LONGEST = 30;
    /** Counted no further: enough to tell a word from a slip, and a common word's row is not written for every file. */
    static final int COUNTED_TO = 1_000;

    /** Below it two words are strangers: one letter wrong in a word of four leaves them this alike. */
    private static final String ALIKE = "0.25";
    private static final int NEAREST = 60;

    /** A word, and about how many revisions hold it. */
    record Word(String word, int files) {
    }

    private final NamedParameterJdbcTemplate jdbc;

    ContentLexicon(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The words of a folded text worth keeping: letters alone - a number or a code is not a word somebody misspells. */
    static void collect(String folded, Collection<String> words) {
        for (String word : folded.split(" ")) {
            if (isWord(word)) {
                words.add(word);
            }
        }
    }

    static boolean isWord(String folded) {
        return folded.length() >= SHORTEST && folded.length() <= LONGEST && folded.codePoints().allMatch(Character::isLetter);
    }

    /** One more revision holding each of these words, given sorted: two writers then never wait on each other in a ring. */
    void add(Collection<String> words) {
        List<String> all = new ArrayList<>(words);
        for (int from = 0; from < all.size(); from += 5_000) {
            String[] some = all.subList(from, Math.min(all.size(), from + 5_000)).toArray(String[]::new);
            jdbc.update("""
                    INSERT INTO content_lexicon (word, files) SELECT word, 1 FROM unnest(CAST(:words AS text[])) AS w(word)
                    ON CONFLICT (word) DO UPDATE SET files = content_lexicon.files + 1 WHERE content_lexicon.files < :most""",
                    new MapSqlParameterSource().addValue("words", some).addValue("most", COUNTED_TO));
        }
    }

    Optional<Word> find(String word) {
        return jdbc.query("SELECT word, files FROM content_lexicon WHERE word = :word",
                new MapSqlParameterSource("word", word), (rs, n) -> new Word(rs.getString(1), rs.getInt(2))).stream().findFirst();
    }

    /** The words most like this one, by the threes of letters they share, through the trigram index - in a transaction. */
    List<Word> nearest(String word) {
        jdbc.getJdbcTemplate().queryForObject("SELECT set_config('pg_trgm.similarity_threshold', ?, TRUE)", String.class, ALIKE);
        return jdbc.query("""
                SELECT word, files FROM content_lexicon
                WHERE word % :word AND word <> :word
                ORDER BY similarity(word, :word) DESC, files DESC, word
                LIMIT :nearest""",
                new MapSqlParameterSource().addValue("word", word).addValue("nearest", NEAREST),
                (rs, n) -> new Word(rs.getString(1), rs.getInt(2)));
    }
}

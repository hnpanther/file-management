package com.hnp.filemanagement.content;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a person types made a query PostgreSQL can be given safely: folded words, each a prefix in the forms Persian
 * writes it, each required of the file, a quoted part a phrase - and nothing typed ever reaching it as syntax.
 */
class ContentQueryTest {

    @Test
    @DisplayName("each word a unit, folded and a prefix; all of them for a page that holds everything, any for its rank")
    void words() {
        ContentQuery query = ContentQuery.of("قرارداد  1403").orElseThrow();
        assertThat(units("قرارداد  1403")).containsExactly("'قرارداد':*", "'1403':*");
        assertThat(query.everyUnit()).isEqualTo("('قرارداد':*) & ('1403':*)");
        assertThat(query.anyUnit()).isEqualTo("('قرارداد':*) | ('1403':*)");
        assertThat(query.terms()).extracting(ContentQuery.Term::folded).containsExactly("قرارداد", "1403");
        assertThat(query.units()).extracting(ContentQuery.Unit::nameKey).containsExactly("قرارداد", "1403");
        assertThat(units("كتاب ۱۴۰۳")).containsExactly("'کتاب':*", "'1403':*");
        assertThat(ContentQuery.of("كتاب").orElseThrow().everyUnit()).isEqualTo("'کتاب':*");
    }

    @Test
    @DisplayName("a part in double quotes is one unit, a phrase, as typed; a code splits into words that follow each other")
    void phrases() {
        assertThat(units("\"قراردادها اجاره\" تهران")).containsExactly("'قراردادها':* <-> 'اجاره':*", "'تهران':*");
        assertThat(units("\"PMP-1201\"")).containsExactly("'PMP':* <-> '1201':*");
        assertThat(ContentQuery.of("\"PMP-1201\"").orElseThrow().units().getFirst().nameKey())
                .as("a name keeps its punctuation").isEqualTo("PMP-1201");
    }

    @Test
    @DisplayName("a word and the one before it are asked as one too: کتاب خانه finds کتابخانه")
    void aWordWrittenAsTwo() {
        assertThat(units("کتاب خانه")).containsExactly("'کتاب':*", "'خانه':* | 'کتابخانه':*");
        assertThat(units("طرح 12")).as("a number joins nothing").containsExactly("'طرح':*", "'12':*");
    }

    @Test
    @DisplayName("a word typed with a half-space is asked as its two parts too: کتاب‌خانه finds کتاب خانه")
    void twoWordsWrittenAsOne() {
        assertThat(units("کتاب\u200cخانه")).containsExactly("'کتابخانه':* | ('کتاب' <-> 'خانه':*)");
        assertThat(units("می\u200cروم")).containsExactly("'میروم':* | ('می' <-> 'روم':*)");
    }

    @Test
    @DisplayName("a plural, however its ending is written, is asked in every plural form and as its singular, whole")
    void plurals() {
        String plural = "'قراردادها':* | 'قرارداد'";
        assertThat(units("قراردادها")).containsExactly(plural);
        assertThat(units("قراردادهای")).containsExactly(plural);
        assertThat(units("قراردادهایی")).containsExactly(plural);
        assertThat(units("قرارداد ها")).as("the ending after a space").containsExactly(plural);
        assertThat(units("قرارداد\u200cها")).containsExactly(plural + " | ('قرارداد' <-> 'ها':*)");
        assertThat(ContentQuery.of("قراردادهای").orElseThrow().units().getFirst().nameKey()).isEqualTo("قرارداد");
        assertThat(units("تنها")).as("too short to be a plural").containsExactly("'تنها':*");
    }

    @Test
    @DisplayName("a word of one letter is matched whole, never as a prefix of half the language")
    void oneLetter() {
        assertThat(units("و ب")).containsExactly("'و'", "'ب' | 'وب':*");
        assertThat(ContentQuery.of("و 5").orElseThrow().terms()).noneMatch(ContentQuery.Term::prefix);
    }

    @Test
    @DisplayName("nothing typed is syntax: quotes, operators and backslashes are spaces between words")
    void noSyntaxGetsThrough() {
        ContentQuery query = ContentQuery.of("1' | 2 & !3:* (4) \\5 <-> 6'''").orElseThrow();
        assertThat(query.everyUnit()).isEqualTo("('1') & ('2') & ('3') & ('4') & ('5') & ('6')");
        for (ContentQuery.Unit unit : ContentQuery.of("a' | b & !c:* (d) \\e <-> f''' \"g' | h\"").orElseThrow().units()) {
            assertThat(unit.tsquery().replace("'", "").replace(":*", "").replace(" | ", "").replace(" <-> ", ""))
                    .matches("[\\p{L}\\p{N}]*");
        }
    }

    @Test
    @DisplayName("nothing to find is no query; the words asked and the length read are bounded")
    void bounds() {
        assertThat(ContentQuery.of(null)).isEmpty();
        assertThat(ContentQuery.of("  ")).isEmpty();
        assertThat(ContentQuery.of("!!! ...")).isEmpty();
        assertThat(ContentQuery.of("\"\"")).isEmpty();
        assertThat(units("w1 w2 w3 w4 w5 w6 w7 w8 w9 w10 w11 w12 w13 w14")).hasSize(ContentQuery.MAX_WORDS);
        assertThat(ContentQuery.of("ک".repeat(5000)).orElseThrow().terms().getFirst().folded())
                .hasSize(ContentQuery.MAX_LENGTH);
    }

    @Test
    @DisplayName("the slips between two words, for did you mean: a letter left out, put in, changed, two changed about")
    void slips() {
        assertThat(SpellingSuggestions.distance("قراداد", "قرارداد")).isEqualTo(1);
        assertThat(SpellingSuggestions.distance("حفارای", "حفاری")).isEqualTo(1);
        assertThat(SpellingSuggestions.distance("بازرصی", "بازرسی")).isEqualTo(1);
        assertThat(SpellingSuggestions.distance("بارزسی", "بازرسی")).as("two changed about").isEqualTo(1);
        assertThat(SpellingSuggestions.distance("نامه", "نامه")).isZero();
        assertThat(SpellingSuggestions.distance("نامه", "گزارش")).isGreaterThan(2);
    }

    private static List<String> units(String typed) {
        return ContentQuery.of(typed).orElseThrow().units().stream().map(ContentQuery.Unit::tsquery).toList();
    }
}

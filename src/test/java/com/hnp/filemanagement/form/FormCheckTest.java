package com.hnp.filemanagement.form;

import com.hnp.filemanagement.form.MetadataForm.Field;
import com.hnp.filemanagement.shared.metadata.FormDefect;
import com.hnp.filemanagement.shared.metadata.MetadataDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;
import java.util.regex.PatternSyntaxException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A document against a form: what is put into the form's shape, what is a defect, and which patterns are understood. */
class FormCheckTest {

    static final List<Field> FIELDS = List.of(
            new Field("no", "شماره", FieldType.TEXT, true, "C-\\d+", "3", "10", null),
            new Field("amount", "مبلغ", FieldType.NUMBER, false, null, "0", "2000000", null),
            new Field("end_date", "پایان", FieldType.DATE, true, null, "2026-01-01", "2030-12-31", null),
            new Field("state", "وضعیت", FieldType.CHOICE, false, null, null, null, List.of("جاری", "پایان یافته")),
            new Field("signed", "امضا", FieldType.BOOLEAN, false, null, null, null, null));
    static final MetadataForm FORM = new MetadataForm(1, "contract", "قرارداد", FormTarget.FOLDER, FormMode.REQUIRE, FIELDS);

    @Test
    @DisplayName("what a person typed or a header carried becomes the field's own type; other keys stay as they are")
    void intoShape() {
        FormCheck.Fitted fitted = fit("""
                {"no":"C-12","amount":"۱٬۵۰۰٬۰۰۰","end_date":"۱۴۰۵/۱۰/۰۵","state":"جاري","signed":"True","other":{"a":[1]}}""");
        assertThat(fitted.defects()).isEmpty();
        assertThat(fitted.json()).isEqualTo(
                "{\"no\":\"C-12\",\"amount\":1500000,\"end_date\":\"2026-12-26\",\"state\":\"جاری\",\"signed\":true,\"other\":{\"a\":[1]}}");
        assertThat(fit("{\"no\":\"C-1\",\"amount\":\" 12.50 \",\"end_date\":\"2026-12-26\"}").json()).contains("\"amount\":12.50");
    }

    @Test
    @DisplayName("every defect is named at once, with its limit and never its value")
    void everyDefect() {
        FormCheck.Fitted fitted = fit("{\"no\":\"secret-value\",\"amount\":2000001,\"end_date\":\"1405-10-05\",\"state\":\"x\",\"signed\":\"maybe\"}");
        assertThat(fitted.defects()).extracting(defect -> defect.key() + ":" + defect.problem())
                .containsExactly("no:TOO_LONG", "amount:TOO_LARGE", "end_date:TOO_EARLY", "state:NOT_CHOICE", "signed:NOT_BOOLEAN");
        assertThat(fitted.defects().toString()).doesNotContain("secret-value");
        assertThat(fit("{}").defects()).extracting(FormDefect::key).containsExactly("no", "end_date");
        assertThat(fit("{\"no\":\"  \",\"end_date\":null}")).satisfies(blank -> {
            assertThat(blank.json()).as("a blank value is none").isNull();
            assertThat(blank.defects()).hasSize(2);
        });
        assertThat(fit("{\"no\":\"D-12\",\"end_date\":\"2026-02-30\",\"amount\":[1]}").defects())
                .extracting(FormDefect::problem).containsExactly(FormDefect.Problem.PATTERN, FormDefect.Problem.NOT_NUMBER,
                        FormDefect.Problem.NOT_DATE);
    }

    @Test
    @DisplayName("a Jalali day there is not is no date: the thirtieth of Esfand only in a leap year")
    void jalaliDays() {
        assertThat(FieldValues.date("1403/12/30")).hasToString("Optional[2025-03-20]");
        assertThat(FieldValues.date("1404/12/30")).isEmpty();
        assertThat(FieldValues.date("1405/13/01")).isEmpty();
        assertThat(FieldValues.date("1405/7/31")).isEmpty();
        assertThat(FieldValues.number("1,50")).isEmpty();
        assertThat(FieldValues.number("1e9")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"(?=a)b", "a(?i)b", "(a)\\1", "a++", "a*+", "[a[b]]", "[a&&b]", "\\bword", "a^b", "a$b", "[]", "(", "a\\", "\\Q.\\E"})
    @DisplayName("a pattern Java and PostgreSQL would read differently is refused")
    void patternsRefused(String pattern) {
        assertThatThrownBy(() -> FieldPattern.of(pattern)).isInstanceOf(PatternSyntaxException.class);
    }

    @Test
    @DisplayName("a pattern matches the whole text, and one that never ends is a defect, not a hung request")
    void patterns() {
        assertThat(FieldPattern.of("^C-[0-9]+$").matches("C-12")).isTrue();
        assertThat(FieldPattern.of("C-[0-9]+").matches("xC-12")).isFalse();
        assertThat(FieldPattern.of("a|bc").matches("ac")).isFalse();
        assertThat(FieldPattern.of("(a+)+b").matches("a".repeat(5_000))).isFalse();
    }

    private static FormCheck.Fitted fit(String json) {
        return FormCheck.fit(FORM, json.equals("{}") ? Optional.empty() : Optional.of(new MetadataDocument(json)));
    }
}

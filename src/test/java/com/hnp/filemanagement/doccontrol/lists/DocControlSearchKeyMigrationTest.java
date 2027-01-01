package com.hnp.filemanagement.doccontrol.lists;

import com.hnp.filemanagement.doccontrol.core.domain.DocControlSearchKey;
import com.hnp.filemanagement.shared.util.SearchKey;
import com.hnp.filemanagement.support.DatabaseSupport;
import com.hnp.filemanagement.support.ServiceIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The migrations fold the rows they find in SQL as {@link SearchKey} folds the ones written after them: {@code V3.34}, and
 * {@code V3.36} over it, which makes the two other letters of a final "h" a plain one.
 */
@ServiceIntegrationTest
class DocControlSearchKeyMigrationTest extends DatabaseSupport {

    /** What V3.36 does to a key V3.34 wrote. */
    private static final String FOLDED = "translate(pg_temp.ims_fold(%s), U&'\\0629\\06D5', U&'\\0647\\0647')";

    @Autowired private JdbcTemplate jdbc;

    @Test
    @DisplayName("The migration's fold is the application's, letter by letter")
    void foldsAlike() throws IOException {
        String migration = Files.readString(Path.of("src/main/resources/db/migration/V3.34__Ims_list_search_keys.sql"), StandardCharsets.UTF_8);
        int from = migration.indexOf("CREATE FUNCTION pg_temp.ims_fold");
        // The pool hands the tests the same connections: another class may have left the function in this one.
        jdbc.execute("DROP FUNCTION IF EXISTS pg_temp.ims_fold(TEXT)");
        jdbc.execute(migration.substring(from, migration.indexOf("ALTER TABLE", from)));

        for (String value : List.of("PR-MNT-014", "دستورالعمل اجرای تعمیرات کمپرسور", "كيفية ي ى ك", "گزارش‌های ۱۴۰۳ و ٤٥٦",
                "مُحَمَّد", "می‌روم  \t با\u00A0هم", "ﻻ ﷲ ﷼ ｆｕｌｌ", "Café Ünï", "آزمون أ إ ؤ ئ ة ۀ هٔ", "کشـــیده",
                "\u200Fراست\u200Eچپ\uFEFF", "100% a_b \\ | «گیومه» ؟ ،", "straße", "")) {
            assertThat(jdbc.queryForObject("SELECT " + FOLDED.formatted("?"), String.class, value)).as(value)
                    .isEqualTo(SearchKey.forSearch(value));
        }
        // And every letter there is on its own, in the blocks a title is written in.
        jdbc.query("SELECT c, " + FOLDED.formatted("chr(c)") + " AS folded FROM generate_series(33, 1791) c WHERE c NOT BETWEEN 1155 AND 1600", row -> {
            int c = row.getInt("c");
            if (Character.isDefined(c)) {
                assertThat(row.getString("folded")).as("U+%04X", c).isEqualTo(SearchKey.forSearch(Character.toString(c)));
            }
        });
        assertThat(DocControlSearchKey.of("PR-۱", "روش كار")).isEqualTo("PR-1\nروشکار");
    }
}

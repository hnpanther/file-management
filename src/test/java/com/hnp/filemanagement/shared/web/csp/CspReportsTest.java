package com.hnp.filemanagement.shared.web.csp;

import com.hnp.filemanagement.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/** What of a browser's report reaches the log: anybody can send one, and its addresses may hold a secret. */
class CspReportsTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-23T08:00:00Z"), java.time.ZoneOffset.UTC);
    private final CspReports reports = new CspReports(JsonMapper.builder().build(), clock);

    @Test
    @DisplayName("the directive, what was blocked and the page, with no id, no query and no sample")
    void whatIsSaid() {
        assertThat(received("script-src-attr", "inline", "https://files.example/files/file-info/481?q=secret"))
                .contains("script-src-attr stopped inline on /files/file-info/* (/js/app.js:12)");
        assertThat(received("img-src", "https://Tracker.example/p.gif?who=7", "https://files.example/users"))
                .contains("img-src stopped tracker.example on /users (/js/app.js:12)");
    }

    @Test
    @DisplayName("a share link's token is not said")
    void noToken() {
        assertThat(received("script-src-elem", "inline", "https://files.example/share/abcdefghij/verify"))
                .hasValueSatisfying(line -> assertThat(line).contains("on /share/*").doesNotContain("abcdefghij"));
    }

    @Test
    @DisplayName("nothing a sender wrote is repeated: no line break, no text, no address")
    void nothingRepeated() {
        assertThat(received("script-src\\nWARN forged", "inline", "https://files.example/")).isEmpty();
        assertThat(received("script-src", "it's a \\n text", "not an address at all"))
                .hasValueSatisfying(line -> assertThat(line).startsWith("script-src stopped something on - "));
        assertThat(reports.received("no json".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(reports.received("[]".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(reports.received(new byte[0])).isEmpty();
    }

    @Test
    @DisplayName("the same thing is said once an hour, and so many different things")
    void once() {
        assertThat(received("img-src", "data", "https://files.example/users")).isPresent();
        assertThat(received("img-src", "data", "https://files.example/users")).isEmpty();
        clock.advance(Duration.ofMinutes(61));
        assertThat(received("img-src", "data", "https://files.example/users")).isPresent();

        for (int i = 1; i < CspReports.MOST; i++) {
            received("img-src", "https://h" + i + ".example/x", "https://files.example/users");
        }
        assertThat(received("font-src", "data", "https://files.example/users")).isEmpty();
        clock.advance(Duration.ofMinutes(61));
        assertThat(received("font-src", "data", "https://files.example/users")).isPresent();
    }

    private java.util.Optional<String> received(String directive, String blocked, String page) {
        return reports.received("""
                {"csp-report": {"effective-directive": "%s", "blocked-uri": "%s", "document-uri": "%s",
                 "source-file": "https://files.example/js/app.js?v=3", "line-number": 12, "script-sample": "sample"}}
                """.formatted(directive, blocked, page).getBytes(StandardCharsets.UTF_8));
    }
}

package com.hnp.filemanagement.identity.otp;

import com.hnp.filemanagement.identity.otp.OtpChallenges.Answer;
import com.hnp.filemanagement.identity.otp.OtpChallenges.Issue;
import com.hnp.filemanagement.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** One code a person: how long it lives, how often it may be guessed at, and how often another is sent. */
class OtpChallengesTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-26T08:00:00Z"), ZoneOffset.UTC);
    private final OtpChallenges underTest = new OtpChallenges(clock, new OtpProperties(null, null, null, null));

    @Test
    @DisplayName("six digits, right once, and only for whom it was sent")
    void rightOnce() {
        String code = underTest.issue(1).code();
        assertThat(code).matches("[0-9]{6}");
        assertThat(underTest.answer(2, code)).isEqualTo(Answer.GONE);
        assertThat(underTest.answer(1, code)).isEqualTo(Answer.RIGHT);
        assertThat(underTest.answer(1, code)).isEqualTo(Answer.GONE);
    }

    @Test
    @DisplayName("good for two minutes, to the second")
    void itsTime() {
        String code = underTest.issue(1).code();
        clock.advance(Duration.ofSeconds(119));
        assertThat(underTest.waiting(1)).isTrue();
        clock.advance(Duration.ofSeconds(1));
        assertThat(underTest.answer(1, code)).isEqualTo(Answer.GONE);
    }

    @Test
    @DisplayName("five wrong guesses end it, the right code after them included, and bring no new one sooner")
    void guesses() {
        String code = underTest.issue(1).code();
        String wrong = code.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < OtpChallenges.GUESSES; i++) {
            assertThat(underTest.answer(1, wrong)).isEqualTo(Answer.WRONG);
        }
        assertThat(underTest.answer(1, code)).isEqualTo(Answer.GONE);
        assertThat(underTest.issue(1).issue()).isEqualTo(Issue.ALREADY_SENT);
    }

    @Test
    @DisplayName("another after a minute, the one before it good no more; the sixth unused one in a quarter of an hour is refused")
    void another() {
        String first = underTest.issue(1).code();
        assertThat(underTest.issue(1).issue()).isEqualTo(Issue.ALREADY_SENT);
        assertThat(underTest.nextAllowed(1)).contains(clock.instant().plusSeconds(60));
        clock.advance(Duration.ofSeconds(60));
        String second = underTest.issue(1).code();
        if (!first.equals(second)) {
            assertThat(underTest.answer(1, first)).isEqualTo(Answer.WRONG);
        }
        for (int i = 0; i < 3; i++) {
            clock.advance(Duration.ofSeconds(60));
            assertThat(underTest.issue(1).issue()).isEqualTo(Issue.NEW);
        }
        clock.advance(Duration.ofSeconds(60));
        assertThat(underTest.issue(1).issue()).isEqualTo(Issue.TOO_MANY);
        assertThat(underTest.issue(2).issue()).as("somebody else's").isEqualTo(Issue.NEW);
        clock.advance(Duration.ofMinutes(10));
        assertThat(underTest.issue(1).issue()).isEqualTo(Issue.NEW);
    }

    @Test
    @DisplayName("one that was not sent after all is dead, not counted, and another may be asked for at once")
    void withdrawn() {
        for (int i = 0; i < 20; i++) {
            OtpChallenges.Issued issued = underTest.issue(1);
            assertThat(issued.issue()).isEqualTo(Issue.NEW);
            underTest.withdraw(1, issued.code());
            assertThat(underTest.answer(1, issued.code())).isEqualTo(Answer.GONE);
        }
    }

    @Test
    @DisplayName("asked for and used by many threads at once: one code sent, and used by one of them")
    void atOnce() throws Exception {
        try (var pool = Executors.newFixedThreadPool(16)) {
            var issued = pool.invokeAll(IntStream.range(0, 64).<Callable<OtpChallenges.Issued>>mapToObj(i -> () -> underTest.issue(1)).toList());
            String code = null;
            int fresh = 0;
            for (var each : issued) {
                if (each.get().issue() == Issue.NEW) {
                    fresh++;
                    code = each.get().code();
                }
            }
            assertThat(fresh).isEqualTo(1);
            String sent = code;
            int right = 0;
            for (var each : pool.invokeAll(IntStream.range(0, 64).<Callable<Answer>>mapToObj(i -> () -> underTest.answer(1, sent)).toList())) {
                right += each.get() == Answer.RIGHT ? 1 : 0;
            }
            assertThat(right).isEqualTo(1);
        }
    }
}

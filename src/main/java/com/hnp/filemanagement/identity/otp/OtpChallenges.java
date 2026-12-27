package com.hnp.filemanagement.identity.otp;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The codes sent and not used yet (roadmap 13.23), one a person. In memory, as {@code LoginAttempts} is: the application
 * runs as one instance, and what a restart forgets is a code somebody asks for again.
 *
 * <p>A code is six digits, good for a while, for one use, and for {@value #GUESSES} wrong guesses. Kept only as a keyed
 * digest, under a key made at the start. <b>Counted by the person, not by the browser</b>: somebody who knows a password
 * and signs in again and again sends the person no more than one message in {@code resend-seconds}, and no more than
 * {@value #UNUSED} unused ones in {@link #WINDOW}.
 */
@Component
public class OtpChallenges {

    static final int GUESSES = 5;
    static final int UNUSED = 5;
    static final Duration WINDOW = Duration.ofMinutes(15);

    /** People remembered before those of no more use are cleared out. */
    private static final int REMEMBERED = 1_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * What is kept of a person: the code good now, when it was sent, the wrong guesses at it, and how many were sent
     * without one being used since {@code windowStart}.
     */
    private record Challenge(byte[] digest, Instant sentAt, Instant until, int wrong, Instant windowStart, int unused) {
    }

    /** What asking for a code came to. */
    public enum Issue {
        /** A new one, to be sent. */
        NEW,
        /** The one sent a moment ago is good still. */
        ALREADY_SENT,
        /** Too many were sent and none used. */
        TOO_MANY
    }

    /** @param code the new code, only with {@link Issue#NEW} */
    public record Issued(Issue issue, String code) {

        @Override
        public String toString() {
            return "Issued[" + issue + "]";
        }
    }

    public enum Answer { RIGHT, WRONG, GONE }

    private final Map<Integer, Challenge> challenges = new ConcurrentHashMap<>();
    private final Clock clock;
    private final Duration validity;
    private final Duration resend;
    private final SecretKeySpec key;

    public OtpChallenges(Clock clock, OtpProperties properties) {
        this.clock = clock;
        this.validity = Duration.ofSeconds(properties.validitySeconds());
        this.resend = Duration.ofSeconds(properties.resendSeconds());
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        this.key = new SecretKeySpec(random, "HmacSHA256");
    }

    /** A new code for this person, the one before it good no more - unless one was sent a moment ago. */
    public Issued issue(int userId) {
        Instant now = Instant.now(clock);
        if (challenges.size() >= REMEMBERED) {
            challenges.values().removeIf(each -> isOver(each, now));
        }
        String code = String.format(java.util.Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        Issue[] issue = new Issue[1];
        challenges.compute(userId, (id, last) -> {
            if (last != null && last.sentAt().plus(resend).isAfter(now)) {
                issue[0] = Issue.ALREADY_SENT;
                return last;
            }
            boolean counting = last != null && last.windowStart().plus(WINDOW).isAfter(now);
            int unused = counting ? last.unused() : 0;
            if (unused >= UNUSED) {
                issue[0] = Issue.TOO_MANY;
                return last;
            }
            issue[0] = Issue.NEW;
            return new Challenge(digest(userId, code), now, now.plus(validity), 0, counting ? last.windowStart() : now, unused + 1);
        });
        return new Issued(issue[0], issue[0] == Issue.NEW ? code : null);
    }

    /** This code was not sent after all: it is good no more, not counted, and another may be asked for at once. */
    public void withdraw(int userId, String code) {
        byte[] digest = digest(userId, code);
        challenges.computeIfPresent(userId, (id, last) -> MessageDigest.isEqual(last.digest(), digest)
                ? new Challenge(new byte[0], Instant.EPOCH, Instant.EPOCH, GUESSES, last.windowStart(), last.unused() - 1) : last);
    }

    /** What the person typed, against the code sent. The right one is used up by this; a wrong one is counted. */
    public Answer answer(int userId, String typed) {
        Instant now = Instant.now(clock);
        byte[] digest = digest(userId, typed == null ? "" : typed);
        Answer[] answer = {Answer.GONE};
        challenges.computeIfPresent(userId, (id, last) -> {
            if (!last.until().isAfter(now) || last.wrong() >= GUESSES) {
                return last;
            }
            if (MessageDigest.isEqual(last.digest(), digest)) {
                answer[0] = Answer.RIGHT;
                return null;
            }
            answer[0] = Answer.WRONG;
            return new Challenge(last.digest(), last.sentAt(), last.until(), last.wrong() + 1, last.windowStart(), last.unused());
        });
        return answer[0];
    }

    /** When another code may be sent to this person; empty for now. */
    public Optional<Instant> nextAllowed(int userId) {
        Challenge last = challenges.get(userId);
        return last == null ? Optional.empty()
                : Optional.of(last.sentAt().plus(resend)).filter(at -> at.isAfter(Instant.now(clock)));
    }

    /** Whether there is a code this person could still type. */
    public boolean waiting(int userId) {
        Challenge last = challenges.get(userId);
        return last != null && last.until().isAfter(Instant.now(clock)) && last.wrong() < GUESSES;
    }

    private static boolean isOver(Challenge challenge, Instant now) {
        return !challenge.until().isAfter(now) && !challenge.windowStart().plus(WINDOW).isAfter(now);
    }

    private byte[] digest(int userId, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update((userId + ":").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(code.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("every Java platform has HmacSHA256", e);
        }
    }
}

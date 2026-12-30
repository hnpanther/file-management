package com.hnp.filemanagement.s3api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Streaming verification rules for {@link S3PartsBody} (issue 188): per-part length and MD5 checks,
 * short-read tolerance for content-type header inspection, and rejection of truncated, extended, or
 * same-length-corrupted staged parts.
 */
class S3PartsBodyTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("short read for type sniffing succeeds without marking verified; full read verifies every part")
    void shortReadAllowedAndFullReadVerifies() throws Exception {
        byte[] part1 = ("%PDF-1.4\n" + "a".repeat(20_000)).getBytes(StandardCharsets.US_ASCII);
        byte[] part2 = "b".repeat(12_345).getBytes(StandardCharsets.US_ASCII);
        Path f1 = write("1.part", part1);
        Path f2 = write("2.part", part2);

        S3PartsBody body = new S3PartsBody("doc.pdf", "application/pdf", List.of(
                new S3PartsBody.ExpectedPart(1, f1, part1.length, md5(part1)),
                new S3PartsBody.ExpectedPart(2, f2, part2.length, md5(part2))
        ), part1.length + part2.length);

        // Short read (simulating ContentTypes.detect reading 8 KB and closing early) must succeed cleanly.
        try (InputStream sniff = body.getInputStream()) {
            byte[] head = sniff.readNBytes(8192);
            assertThat(head).hasSize(8192);
            assertThat(new String(head, 0, 8, StandardCharsets.US_ASCII)).isEqualTo("%PDF-1.4");
        }
        assertThat(body.isVerified(2, part1.length + part2.length)).isFalse();

        // Full read streams both parts in order and marks verified.
        byte[] all;
        try (InputStream in = body.getInputStream()) {
            all = in.readAllBytes();
        }
        assertThat(all).hasSize(part1.length + part2.length);
        assertThat(body.isVerified(2, part1.length + part2.length)).isTrue();
    }

    @Test
    @DisplayName("truncated, extended, same-length-corrupted, or missing staged parts fail with InvalidPart")
    void detectsTruncationOvershootCorruptionAndMissingPart() throws Exception {
        byte[] part1 = ("%PDF-1.4\n" + "x".repeat(4096)).getBytes(StandardCharsets.US_ASCII);
        byte[] part2 = "y".repeat(4096).getBytes(StandardCharsets.US_ASCII);
        Path f1 = write("p1.part", part1);
        Path f2 = write("p2.part", part2);

        // 1) Truncated part 2
        Files.write(f2, "y".repeat(4000).getBytes(StandardCharsets.US_ASCII));
        S3PartsBody truncated = new S3PartsBody("doc.pdf", "application/pdf", List.of(
                new S3PartsBody.ExpectedPart(1, f1, part1.length, md5(part1)),
                new S3PartsBody.ExpectedPart(2, f2, part2.length, md5(part2))
        ), part1.length + part2.length);
        assertThatThrownBy(() -> {
            try (InputStream in = truncated.getInputStream()) {
                in.readAllBytes();
            }
        }).isInstanceOf(S3MultipartService.InvalidPart.class).hasMessageContaining("size");
        assertThat(truncated.isVerified(2, part1.length + part2.length)).isFalse();

        // 2) Extended part 2 (extra bytes appended)
        Files.write(f2, "y".repeat(4100).getBytes(StandardCharsets.US_ASCII));
        S3PartsBody extended = new S3PartsBody("doc.pdf", "application/pdf", List.of(
                new S3PartsBody.ExpectedPart(1, f1, part1.length, md5(part1)),
                new S3PartsBody.ExpectedPart(2, f2, part2.length, md5(part2))
        ), part1.length + part2.length);
        assertThatThrownBy(() -> {
            try (InputStream in = extended.getInputStream()) {
                in.readAllBytes();
            }
        }).isInstanceOf(S3MultipartService.InvalidPart.class).hasMessageContaining("exceeds");
        assertThat(extended.isVerified(2, part1.length + part2.length)).isFalse();

        // 3) Same-length corruption in part 2
        byte[] flipped = part2.clone();
        flipped[2000] = 'Z';
        Files.write(f2, flipped);
        S3PartsBody corrupted = new S3PartsBody("doc.pdf", "application/pdf", List.of(
                new S3PartsBody.ExpectedPart(1, f1, part1.length, md5(part1)),
                new S3PartsBody.ExpectedPart(2, f2, part2.length, md5(part2))
        ), part1.length + part2.length);
        assertThatThrownBy(() -> {
            try (InputStream in = corrupted.getInputStream()) {
                in.readAllBytes();
            }
        }).isInstanceOf(S3MultipartService.InvalidPart.class).hasMessageContaining("digest");
        assertThat(corrupted.isVerified(2, part1.length + part2.length)).isFalse();

        // 4) Missing part 2
        Files.delete(f2);
        S3PartsBody missing = new S3PartsBody("doc.pdf", "application/pdf", List.of(
                new S3PartsBody.ExpectedPart(1, f1, part1.length, md5(part1)),
                new S3PartsBody.ExpectedPart(2, f2, part2.length, md5(part2))
        ), part1.length + part2.length);
        assertThatThrownBy(() -> {
            try (InputStream in = missing.getInputStream()) {
                in.readAllBytes();
            }
        }).isInstanceOf(S3MultipartService.InvalidPart.class);
    }

    private Path write(String name, byte[] bytes) throws Exception {
        Path path = tempDir.resolve(name);
        Files.write(path, bytes);
        return path;
    }

    private static String md5(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    }
}

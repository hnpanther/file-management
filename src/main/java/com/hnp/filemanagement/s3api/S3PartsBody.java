package com.hnp.filemanagement.s3api;

import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * A completed multipart upload's bytes - its parts' files, in order - presented as the one
 * {@link MultipartFile} the upload path takes (roadmap 9.10 step 5), so that a file sent in parts is
 * checked, stored and recorded by the same code as one sent whole.
 *
 * <p>Read as one stream, each part opened as the one before it ends: bounded memory, no copy, no
 * part buffered in memory. While streaming, every part's actual byte count and MD5 digest are
 * verified against the values recorded at {@code UploadPart} time (issue 188). Short reads (such as
 * {@code ContentTypes.detect} reading only the file header and closing early) are allowed cleanly;
 * {@link #isVerified(int, long)} confirms that a full streaming pass verified every expected part
 * and the exact aggregate byte count before completion commits.
 */
final class S3PartsBody implements MultipartFile {

    /** One staged part's file and the size and MD5 recorded when it was received. */
    record ExpectedPart(int partNumber, Path path, long size, String md5) {
        ExpectedPart {
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(md5, "md5");
        }
    }

    private final String name;
    private final String contentType;
    private final List<ExpectedPart> parts;
    private final long size;

    private boolean verified;
    private int verifiedPartCount;
    private long verifiedByteCount;

    S3PartsBody(String name, String contentType, List<ExpectedPart> parts, long size) {
        this.name = name;
        this.contentType = contentType == null || contentType.isBlank() ? "application/octet-stream" : contentType;
        this.parts = List.copyOf(parts);
        this.size = size;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getOriginalFilename() {
        return name;
    }

    @Override
    public String getContentType() {
        return contentType;
    }

    @Override
    public boolean isEmpty() {
        return size == 0;
    }

    @Override
    public long getSize() {
        return size;
    }

    /** Whether a full stream read completed every expected part with matching per-part lengths, digests, and total bytes. */
    boolean isVerified(int expectedParts, long expectedSize) {
        return verified && verifiedPartCount == expectedParts && verifiedByteCount == expectedSize;
    }

    private void recordVerified(int completedParts, long totalBytes) {
        this.verified = true;
        this.verifiedPartCount = completedParts;
        this.verifiedByteCount = totalBytes;
    }

    /** The whole body in memory - part of the interface, and not used by the upload path. */
    @Override
    public byte[] getBytes() throws IOException {
        try (InputStream in = getInputStream()) {
            return in.readAllBytes();
        }
    }

    /**
     * The parts one after another, each opened as the one before it reaches EOF, verifying each
     * part's actual byte length and MD5 digest as its bytes stream through.
     */
    @Override
    public InputStream getInputStream() {
        return new VerifyingPartsInputStream();
    }

    @Override
    public void transferTo(File destination) throws IOException {
        try (InputStream in = getInputStream(); OutputStream out = Files.newOutputStream(destination.toPath())) {
            in.transferTo(out);
        }
    }

    /**
     * Streams each staged part in order with O(1) memory, checking per-part length and MD5 digest
     * at every part boundary (and immediately on overshoot) plus aggregate counts at final EOF.
     * Closing before EOF (e.g. a content-type header sniff) closes the open file without error.
     */
    private final class VerifyingPartsInputStream extends InputStream {

        private final byte[] singleByte = new byte[1];
        private int nextPartIndex;
        private ExpectedPart currentPart;
        private InputStream currentStream;
        private MessageDigest currentDigest;
        private long currentPartBytes;
        private int completedParts;
        private long totalBytes;
        private boolean finished;

        @Override
        public int read() throws IOException {
            int n = read(singleByte, 0, 1);
            return n == -1 ? -1 : singleByte[0] & 0xFF;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, buffer.length);
            if (length == 0) {
                return 0;
            }
            if (finished) {
                return -1;
            }
            while (true) {
                if (currentStream == null && !openNextPart()) {
                    verifyAggregateAndFinish();
                    return -1;
                }
                int n = currentStream.read(buffer, offset, length);
                if (n > 0) {
                    currentDigest.update(buffer, offset, n);
                    currentPartBytes += n;
                    totalBytes += n;
                    if (currentPartBytes > currentPart.size()) {
                        ExpectedPart part = currentPart;
                        closeCurrentQuietly();
                        throw new S3MultipartService.InvalidPart(
                                "part " + part.partNumber() + " on disk exceeds its recorded size ("
                                        + part.size() + " bytes)");
                    }
                    return n;
                }
                if (n == -1) {
                    finishCurrentPart();
                }
            }
        }

        private boolean openNextPart() {
            if (nextPartIndex >= parts.size()) {
                return false;
            }
            ExpectedPart part = parts.get(nextPartIndex++);
            try {
                currentStream = Files.newInputStream(part.path());
            } catch (IOException e) {
                throw new S3MultipartService.InvalidPart(
                        "part " + part.partNumber() + " could not be read from disk");
            }
            currentPart = part;
            currentDigest = md5();
            currentPartBytes = 0;
            return true;
        }

        private void finishCurrentPart() throws IOException {
            ExpectedPart part = currentPart;
            long actualSize = currentPartBytes;
            String actualMd5 = HexFormat.of().formatHex(currentDigest.digest());
            InputStream closing = currentStream;
            currentStream = null;
            currentPart = null;
            currentDigest = null;
            currentPartBytes = 0;
            closing.close();

            if (actualSize != part.size()) {
                throw new S3MultipartService.InvalidPart(
                        "part " + part.partNumber() + " on disk does not match its recorded size: expected "
                                + part.size() + " bytes, read " + actualSize);
            }
            if (!actualMd5.equalsIgnoreCase(part.md5())) {
                throw new S3MultipartService.InvalidPart(
                        "part " + part.partNumber() + " on disk does not match its recorded digest");
            }
            completedParts++;
        }

        private void verifyAggregateAndFinish() {
            finished = true;
            if (completedParts != parts.size() || totalBytes != size) {
                throw new S3MultipartService.InvalidPart(
                        "multipart body incomplete: expected " + parts.size() + " part(s) and " + size
                                + " bytes, verified " + completedParts + " part(s) and " + totalBytes + " bytes");
            }
            recordVerified(completedParts, totalBytes);
        }

        @Override
        public void close() throws IOException {
            InputStream closing = currentStream;
            currentStream = null;
            currentPart = null;
            currentDigest = null;
            if (closing != null) {
                closing.close();
            }
        }

        private void closeCurrentQuietly() {
            try {
                close();
            } catch (IOException ignored) {
                // Already throwing a verification failure.
            }
        }
    }

    private static MessageDigest md5() {
        try {
            return MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 is part of every JDK", e);
        }
    }
}

package com.hnp.filemanagement.webdav;

import com.hnp.filemanagement.file.web.UploadTempDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.InputStreamSource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Per-user private scratch area for Microsoft Office and OS temporary/lock files (roadmap 13.19).
 *
 * <p>Office saves by creating {@code ~$doc.docx}, writing {@code ~WRL1234.tmp}, renaming the
 * original away, and renaming the temp file onto the original. Keeping scratch files outside the
 * DMS tree — isolated per user and never visible to anyone else — lets Office save directly onto a
 * WebDAV drive while producing a single clean DMS revision and zero pollution in folder listings,
 * history, webhooks, or content extraction.
 *
 * <p>Bytes are streamed to disk and back, never held in memory. No folder quota counts them, so
 * each user has a limit of their own ({@code filemanagement.webdav.scratch-quota}): without one, a
 * signed-in user could fill the disk every upload is spooled to.
 */
@Component
public class WebDavScratchStore {

    private static final Logger logger = LoggerFactory.getLogger(WebDavScratchStore.class);

    private static final Set<String> OS_JUNK_NAMES = Set.of(".ds_store", "thumbs.db", "desktop.ini");

    public record ScratchEntry(String name, long size, Instant lastModified, String lockToken) {}

    /** The user's scratch area has no room for these bytes - a 507 on the drive. */
    public static final class ScratchQuotaExceeded extends RuntimeException {
        ScratchQuotaExceeded(int userId, long used, long incoming, long quota) {
            super("webdav scratch of user id=" + userId + " holds " + used + " bytes; " + incoming
                    + " more would exceed " + quota);
        }
    }

    private record ScratchLock(String token, Instant expiresAt) {}

    private final Path scratchRoot;
    private final WebDavProperties properties;
    private final Clock clock;
    private final Map<String, ScratchLock> scratchLocks = new ConcurrentHashMap<>();

    public WebDavScratchStore(UploadTempDirectory uploadTempDirectory,
                              WebDavProperties properties,
                              Clock clock) {
        this.scratchRoot = uploadTempDirectory.path().resolve("webdav-scratch").toAbsolutePath().normalize();
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Returns true for Office lock/temp files and OS metadata files that should live in the user's
     * private scratch area rather than being stored as DMS documents.
     */
    public static boolean isScratchName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (OS_JUNK_NAMES.contains(lower)) {
            return true;
        }
        if (fileName.startsWith("~$") || fileName.startsWith("._")) {
            return true;
        }
        return lower.endsWith(".tmp") || lower.endsWith(".wbk") || lower.endsWith(".asd")
                || lower.endsWith(".part") || lower.endsWith(".crdownload");
    }

    /**
     * Keeps these bytes under this name, replacing what was there. They are written beside the target
     * and moved onto it, so a copy that fails half way leaves the previous bytes as they were.
     *
     * @param size how many bytes the source holds, for the user's quota
     */
    public ScratchEntry put(int userId, int folderId, String fileName, InputStreamSource source, long size)
            throws IOException {
        Path bin = dataPath(userId, folderId, fileName);
        Files.createDirectories(bin.getParent());
        long used = usedBy(userId) - (Files.isRegularFile(bin) ? Files.size(bin) : 0);
        long quota = properties.scratchQuota().toBytes();
        if (used + size > quota) {
            throw new ScratchQuotaExceeded(userId, used, size, quota);
        }
        Path incoming = Files.createTempFile(bin.getParent(), "in-", ".part");
        try {
            try (InputStream in = source.getInputStream()) {
                Files.copy(in, incoming, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(incoming, bin, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(incoming);
        }
        Files.writeString(namePath(userId, folderId, fileName), fileName, StandardCharsets.UTF_8);
        return find(userId, folderId, fileName)
                .orElseThrow(() -> new IOException("scratch file is gone after it was written"));
    }

    public Optional<ScratchEntry> find(int userId, int folderId, String fileName) {
        Path bin = dataPath(userId, folderId, fileName);
        if (!Files.isRegularFile(bin)) {
            return Optional.empty();
        }
        try {
            long size = Files.size(bin);
            Instant mtime = Files.getLastModifiedTime(bin).toInstant();
            return Optional.of(new ScratchEntry(fileName, size, mtime, tokenOf(userId, folderId, fileName)));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** The bytes, opened anew on each call. */
    public InputStreamSource source(int userId, int folderId, String fileName) {
        Path bin = dataPath(userId, folderId, fileName);
        return () -> Files.newInputStream(bin);
    }

    /** Renames within the user's own area - no byte is copied. */
    public void move(int userId, int fromFolderId, String fromName, int toFolderId, String toName) throws IOException {
        Path target = dataPath(userId, toFolderId, toName);
        Files.createDirectories(target.getParent());
        Files.move(dataPath(userId, fromFolderId, fromName), target, StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(namePath(userId, toFolderId, toName), toName, StandardCharsets.UTF_8);
        delete(userId, fromFolderId, fromName);
    }

    public boolean delete(int userId, int folderId, String fileName) {
        scratchLocks.remove(lockKey(userId, folderId, fileName));
        try {
            boolean removed = Files.deleteIfExists(dataPath(userId, folderId, fileName));
            Files.deleteIfExists(namePath(userId, folderId, fileName));
            return removed;
        } catch (IOException e) {
            logger.warn("could not delete a webdav scratch file of user id={} folder id={}; the sweep will",
                    userId, folderId, e);
            return false;
        }
    }

    public List<ScratchEntry> listForFolder(int userId, int folderId) {
        Path dir = folderDir(userId, folderId);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        List<ScratchEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.filter(f -> f.getFileName().toString().endsWith(".name")).toList()) {
                String origName = Files.readString(p, StandardCharsets.UTF_8);
                find(userId, folderId, origName).ifPresent(entries::add);
            }
        } catch (IOException e) {
            logger.debug("could not list webdav scratch dir {}", dir, e);
        }
        return entries;
    }

    /** The caller's lock on a scratch name: the token it already has, or a new one, for this long from now. */
    public String lock(int userId, int folderId, String fileName, Duration duration) {
        Instant now = Instant.now(clock);
        return scratchLocks.compute(lockKey(userId, folderId, fileName), (key, held) -> new ScratchLock(
                held != null && held.expiresAt().isAfter(now) ? held.token() : UUID.randomUUID().toString(),
                now.plus(duration))).token();
    }

    public boolean unlock(int userId, int folderId, String fileName, String token) {
        if (token == null || !token.equals(tokenOf(userId, folderId, fileName))) {
            return false;
        }
        scratchLocks.remove(lockKey(userId, folderId, fileName));
        return true;
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void sweepExpired() {
        Instant now = Instant.now(clock);
        scratchLocks.values().removeIf(lock -> !lock.expiresAt().isAfter(now));
        if (!Files.isDirectory(scratchRoot)) {
            return;
        }
        Instant cutoff = now.minus(Duration.ofHours(properties.scratchRetentionHours()));
        int removed = 0;
        try (Stream<Path> walk = Files.walk(scratchRoot)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                try {
                    if (Files.getLastModifiedTime(p).toInstant().isBefore(cutoff)) {
                        Files.deleteIfExists(p);
                        removed++;
                    }
                } catch (IOException e) {
                    logger.debug("could not sweep a webdav scratch file", e);
                }
            }
        } catch (IOException e) {
            logger.debug("webdav scratch sweep failed", e);
        }
        if (removed > 0) {
            logger.info("webdav scratch sweep removed {} expired temp file(s)", removed);
        }
    }

    private long usedBy(int userId) throws IOException {
        Path dir = scratchRoot.resolve("u-" + userId);
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).mapToLong(file -> {
                try {
                    return Files.size(file);
                } catch (IOException gone) {
                    return 0; // removed by another request of the same person meanwhile
                }
            }).sum();
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private String tokenOf(int userId, int folderId, String fileName) {
        ScratchLock lock = scratchLocks.get(lockKey(userId, folderId, fileName));
        return lock != null && lock.expiresAt().isAfter(Instant.now(clock)) ? lock.token() : null;
    }

    private Path folderDir(int userId, int folderId) {
        Path p = scratchRoot.resolve("u-" + userId).resolve("f-" + folderId).normalize();
        if (!p.startsWith(scratchRoot)) {
            throw new IllegalArgumentException("invalid scratch path");
        }
        return p;
    }

    private Path dataPath(int userId, int folderId, String fileName) {
        return folderDir(userId, folderId).resolve(encodeName(fileName) + ".bin");
    }

    private Path namePath(int userId, int folderId, String fileName) {
        return folderDir(userId, folderId).resolve(encodeName(fileName) + ".name");
    }

    /**
     * A digest, not the name's own bytes: a Persian name of 70 characters is 280 hexadecimal digits,
     * and no file system takes a name over 255. The name itself is in the {@code .name} file.
     */
    private static String encodeName(String fileName) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(fileName.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform has SHA-256", e);
        }
    }

    private static String lockKey(int userId, int folderId, String fileName) {
        return userId + ":" + folderId + ":" + fileName.toLowerCase(Locale.ROOT);
    }
}

package com.hnp.filemanagement.webdav;

import com.hnp.filemanagement.file.web.UploadTempDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
 */
@Component
public class WebDavScratchStore {

    private static final Logger logger = LoggerFactory.getLogger(WebDavScratchStore.class);

    private static final Set<String> OS_JUNK_NAMES = Set.of(".ds_store", "thumbs.db", "desktop.ini");

    public record ScratchEntry(String name, long size, Instant lastModified, String lockToken) {}

    private final Path scratchRoot;
    private final WebDavProperties properties;
    private final Clock clock;
    private final Map<String, String> scratchLocks = new ConcurrentHashMap<>();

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
        if (lower.startsWith("~wrl") && lower.endsWith(".tmp")) {
            return true;
        }
        return lower.endsWith(".tmp") || lower.endsWith(".wbk") || lower.endsWith(".asd")
                || lower.endsWith(".part") || lower.endsWith(".crdownload");
    }

    public ScratchEntry put(int userId, int folderId, String fileName, InputStream body, long maxBytes) throws IOException {
        Path bin = dataPath(userId, folderId, fileName);
        Files.createDirectories(bin.getParent());
        long written = 0;
        try (OutputStream out = Files.newOutputStream(bin)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = body.read(buf)) != -1) {
                written += n;
                if (maxBytes > 0 && written > maxBytes) {
                    throw new IOException("scratch file exceeds limit");
                }
                out.write(buf, 0, n);
            }
        } catch (IOException e) {
            Files.deleteIfExists(bin);
            throw e;
        }
        Files.writeString(namePath(userId, folderId, fileName), fileName, StandardCharsets.UTF_8);
        Instant now = Instant.now(clock);
        return new ScratchEntry(fileName, written, now, scratchLocks.get(lockKey(userId, folderId, fileName)));
    }

    public ScratchEntry putBytes(int userId, int folderId, String fileName, byte[] bytes) throws IOException {
        Path bin = dataPath(userId, folderId, fileName);
        Files.createDirectories(bin.getParent());
        Files.write(bin, bytes == null ? new byte[0] : bytes);
        Files.writeString(namePath(userId, folderId, fileName), fileName, StandardCharsets.UTF_8);
        return new ScratchEntry(fileName, bytes == null ? 0 : bytes.length, Instant.now(clock),
                scratchLocks.get(lockKey(userId, folderId, fileName)));
    }

    public Optional<ScratchEntry> find(int userId, int folderId, String fileName) {
        Path bin = dataPath(userId, folderId, fileName);
        if (!Files.isRegularFile(bin)) {
            return Optional.empty();
        }
        try {
            long size = Files.size(bin);
            Instant mtime = Files.getLastModifiedTime(bin).toInstant();
            return Optional.of(new ScratchEntry(fileName, size, mtime, scratchLocks.get(lockKey(userId, folderId, fileName))));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public byte[] readBytes(int userId, int folderId, String fileName) throws IOException {
        return Files.readAllBytes(dataPath(userId, folderId, fileName));
    }

    public boolean delete(int userId, int folderId, String fileName) {
        scratchLocks.remove(lockKey(userId, folderId, fileName));
        try {
            boolean removed = Files.deleteIfExists(dataPath(userId, folderId, fileName));
            Files.deleteIfExists(namePath(userId, folderId, fileName));
            return removed;
        } catch (IOException e) {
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

    public String lock(int userId, int folderId, String fileName) {
        return scratchLocks.computeIfAbsent(lockKey(userId, folderId, fileName), k -> UUID.randomUUID().toString());
    }

    public boolean unlock(int userId, int folderId, String fileName, String token) {
        return token != null && scratchLocks.remove(lockKey(userId, folderId, fileName), token);
    }

    @Scheduled(fixedDelayString = "PT1H")
    public void sweepExpired() {
        if (!Files.isDirectory(scratchRoot)) {
            return;
        }
        Instant cutoff = Instant.now(clock).minus(Duration.ofHours(properties.scratchRetentionHours()));
        int removed = 0;
        try (Stream<Path> walk = Files.walk(scratchRoot)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                try {
                    if (Files.getLastModifiedTime(p).toInstant().isBefore(cutoff)) {
                        Files.deleteIfExists(p);
                        removed++;
                    }
                } catch (IOException ignored) {
                }
            }
        } catch (IOException e) {
            logger.debug("webdav scratch sweep failed", e);
        }
        if (removed > 0) {
            logger.info("webdav scratch sweep removed {} expired temp file(s)", removed);
        }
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

    private static String encodeName(String fileName) {
        return HexFormat.of().formatHex(fileName.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
    }

    private static String lockKey(int userId, int folderId, String fileName) {
        return userId + ":" + folderId + ":" + fileName.toLowerCase(Locale.ROOT);
    }
}

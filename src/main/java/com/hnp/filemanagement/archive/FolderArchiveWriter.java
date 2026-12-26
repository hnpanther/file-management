package com.hnp.filemanagement.archive;

import com.hnp.filemanagement.storage.BlobStore;
import com.hnp.filemanagement.storage.StorageKey;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Writes a {@link FolderArchive} as a ZIP, a file at a time from the store to the receiver: nothing is built on disk or
 * in memory, no transaction is open and no connection is held.
 *
 * <p><b>A ZIP that fails half way is never finished.</b> What makes it one - the list of its files, at the end - is
 * written only after the last file, so whatever is thrown here leaves something no program opens as a whole ZIP.
 */
@Component
public class FolderArchiveWriter {

    private static final int BUFFER = 64 * 1024;

    /**
     * What is worth compressing. A PDF, an Office document, a picture or an archive is compressed already: doing it again
     * takes nothing off and costs a processor core at 40 MB/s - for as long as each receiver's ZIP lasts - where passing
     * it through costs nothing.
     */
    private static final Set<String> COMPRESSIBLE = Set.of("txt", "csv", "tsv", "log", "md", "xml", "json", "yaml", "yml",
            "htm", "html", "css", "js", "sql", "rtf", "svg", "bmp", "doc", "xls", "ppt", "msg", "eml");

    private final BlobStore blobStore;
    private final MessageSource messageSource;
    private final Clock clock;

    public FolderArchiveWriter(BlobStore blobStore, MessageSource messageSource, Clock clock) {
        this.blobStore = blobStore;
        this.messageSource = messageSource;
        this.clock = clock;
    }

    /** The note in a ZIP some files were left out of: beside the folder's own files, first in the ZIP. */
    static String incompletePath(String folderName) {
        return FolderArchiveService.safePath(folderName + "/_INCOMPLETE.txt");
    }

    /**
     * @param out     where it goes; neither closed nor, on a failure, finished
     * @param sending told of each file as its bytes begin to go
     */
    public void write(FolderArchive archive, OutputStream out, Consumer<FolderArchive.Entry> sending) throws IOException {
        // Never closed: closing would finish the ZIP, and one that failed must not look whole. Its deflater is ours to end.
        Deflated zip = new Deflated(out);
        try {
            if (!archive.complete()) {
                zip.putNextEntry(entry(incompletePath(archive.folderName()), Instant.now(clock)));
                // A byte order mark, or the text is unreadable in an older Notepad.
                zip.write(("\uFEFF" + messageSource.getMessage("archive.incomplete", null, Locale.forLanguageTag("fa")))
                        .getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            byte[] buffer = new byte[BUFFER];
            for (FolderArchive.Entry file : archive.entries()) {
                try (InputStream bytes = blobStore.open(StorageKey.of(file.storageKey())).getInputStream()) {
                    sending.accept(file);
                    String extension = file.fileName().substring(file.fileName().lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                    zip.setLevel(COMPRESSIBLE.contains(extension) ? Deflater.BEST_SPEED : Deflater.NO_COMPRESSION);
                    zip.putNextEntry(entry(file.path(), file.storedAt()));
                    for (int read = bytes.read(buffer); read >= 0; read = bytes.read(buffer)) {
                        zip.write(buffer, 0, read);
                    }
                    zip.closeEntry();
                }
            }
            zip.finish();
        } finally {
            zip.end();
        }
    }

    /** A ZIP holds a wall clock and no zone: the installation's, never the server's. */
    private ZipEntry entry(String path, Instant at) {
        ZipEntry entry = new ZipEntry(path);
        entry.setTimeLocal(LocalDateTime.ofInstant(at, clock.getZone()));
        return entry;
    }

    private static final class Deflated extends ZipOutputStream {

        Deflated(OutputStream out) {
            super(out, StandardCharsets.UTF_8);
            // Java's own is 512 bytes: a write to the connection for each half kilobyte.
            buf = new byte[BUFFER];
        }

        /** Frees the deflater's native memory, which only {@link #close()} would. */
        void end() {
            def.end();
        }
    }
}

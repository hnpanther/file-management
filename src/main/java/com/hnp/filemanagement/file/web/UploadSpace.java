package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.UploadSpaceException;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.web.GlobalGeneralLogging;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * The room uploads are received in (roadmap 13.21): the disk of {@link UploadTempDirectory}. Every upload reserves
 * what it will take before a byte of it is written, so that several large ones at once are refused one by one with
 * a plain answer, instead of all failing together on a full disk.
 *
 * <ul>
 *   <li>What is free is asked of the disk itself, less {@code filemanagement.upload.temp-min-free} and less what the
 *       uploads in progress have yet to write.</li>
 *   <li>Beside an upload of theirs in progress, a person's next one gets half of the room left at most: with many
 *       at once nobody takes all of it.</li>
 * </ul>
 */
@Component
public class UploadSpace {

    private static final Logger logger = LoggerFactory.getLogger(UploadSpace.class);

    /** What an upload of unknown length reserves at a time. */
    static final long STEP = 32L * 1024 * 1024;

    private final Path directory;
    private final long minFree;
    private final LongSupplier usable;
    private final Set<Reservation> active = new HashSet<>();

    @Autowired
    public UploadSpace(UploadTempDirectory directory,
                       @Value("${filemanagement.upload.temp-min-free:500MB}") DataSize minFree) {
        this(directory.path(), minFree.toBytes(), () -> usableSpaceOf(directory.path()));
    }

    /** @param usable the bytes free on the disk now */
    public UploadSpace(Path directory, long minFree, LongSupplier usable) {
        this.directory = directory;
        this.minFree = Math.max(0, minFree);
        this.usable = usable;
    }

    public Path directory() {
        return directory;
    }

    /**
     * Room for an upload written by the application, which says how it goes ({@link Reservation#written}).
     *
     * @param bytes its length, or -1 when it is not known: then room is taken as it comes
     * @throws UploadSpaceException there is none now
     */
    public Reservation reserve(long bytes) {
        return reserve(bytes < 0 ? 0 : bytes, false);
    }

    /** Room for a form, which the server writes by itself: how far it is, is read off its files. */
    Reservation reserveForm(long bytes) {
        return reserve(bytes, true);
    }

    private synchronized Reservation reserve(long bytes, boolean form) {
        UserDetailsImpl principal = GlobalGeneralLogging.currentPrincipal();
        Reservation reservation = new Reservation(principal == null ? null : principal.getId(), form);
        requireRoom(reservation, bytes);
        reservation.size = bytes;
        active.add(reservation);
        return reservation;
    }

    private synchronized void grow(Reservation reservation, long needed) {
        long more = Math.max(STEP, needed - reservation.size);
        requireRoom(reservation, more);
        reservation.size += more;
    }

    private void requireRoom(Reservation wanting, long more) {
        long forms = 0;
        long unwritten = 0;
        boolean hasAnother = false;
        for (Reservation each : active) {
            if (each.form) {
                forms += each.size;
            } else {
                unwritten += Math.max(0, each.size - each.written);
            }
            hasAnother |= each != wanting && Objects.equals(each.owner, wanting.owner);
        }
        if (forms > 0) {
            unwritten += Math.max(0, forms - bytesOfForms());
        }
        long free = usable.getAsLong();
        long room = free - minFree - unwritten;
        if (more > room) {
            throw new UploadSpaceException("no temporary room for " + more + " more bytes in " + directory + ": " + free
                    + " free, " + minFree + " kept free, " + unwritten + " awaited by " + active.size() + " uploads");
        }
        if (hasAnother && more > room / 2) {
            throw new UploadSpaceException("user id=" + wanting.owner + " has another upload in progress, and " + more
                    + " more bytes are over half of the temporary room left, " + room + " bytes");
        }
    }

    /** What the server has written of the forms being received. */
    private long bytesOfForms() {
        long bytes = 0;
        try (DirectoryStream<Path> parts = Files.newDirectoryStream(directory, UploadTempFiles.FORM_PARTS)) {
            for (Path part : parts) {
                try {
                    bytes += Files.size(part);
                } catch (IOException gone) {
                    // Its request ended meanwhile.
                }
            }
        } catch (IOException e) {
            logger.warn("the forms being received in {} could not be measured: {}", directory, e.getMessage());
        }
        return bytes;
    }

    /** A disk that will not say, or answers nonsense, refuses nothing: the write itself then fails if it is full. */
    private static long usableSpaceOf(Path directory) {
        try {
            FileStore store = Files.getFileStore(directory);
            long usable = store.getUsableSpace();
            return usable < 0 || store.getTotalSpace() <= 0 ? Long.MAX_VALUE / 2 : usable;
        } catch (IOException | SecurityException e) {
            logger.warn("the free space of {} is not known: {}", directory, e.getMessage());
            return Long.MAX_VALUE / 2;
        }
    }

    /** Room taken by one upload; close it when its temporary file is gone, or is somebody else's to count. */
    public final class Reservation implements AutoCloseable {

        private final Integer owner;
        private final boolean form;
        /** Written under the lock of {@link UploadSpace} only. */
        private volatile long size;
        /** Written by the upload's own thread only. */
        private volatile long written;

        private Reservation(Integer owner, boolean form) {
            this.owner = owner;
            this.form = form;
        }

        /**
         * Say this before writing on: so many bytes in all. An upload longer than it said takes more room here.
         *
         * @throws UploadSpaceException there is no more
         */
        public void written(long total) {
            if (total > size) {
                grow(this, total);
            }
            written = total;
        }

        /** All of it has arrived: what was taken beyond it is given back. */
        void complete() {
            synchronized (UploadSpace.this) {
                size = written;
            }
        }

        @Override
        public void close() {
            synchronized (UploadSpace.this) {
                active.remove(this);
            }
        }
    }
}

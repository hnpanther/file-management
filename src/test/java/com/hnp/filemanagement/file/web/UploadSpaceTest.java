package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.UploadSpaceException;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The room uploads are received in (roadmap 13.21), on a disk whose free space the test sets. */
class UploadSpaceTest {

    private static final long MB = 1024L * 1024L;
    private static final long GB = 1024L * MB;

    @TempDir
    Path directory;

    private final AtomicLong free = new AtomicLong(10 * GB);
    private UploadSpace space;

    @BeforeEach
    void setUp() {
        space = new UploadSpace(directory, GB, free::get);
        as(1);
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void as(int userId) {
        UserDetailsImpl user = new UserDetailsImpl();
        user.setId(userId);
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(user, null, List.of()));
    }

    @Test
    @DisplayName("an upload fits up to what is kept free, and a refused one leaves nothing reserved")
    void keepsTheReserve() {
        assertThatThrownBy(() -> space.reserve(9 * GB + 1)).isInstanceOf(UploadSpaceException.class);
        try (var whole = space.reserve(9 * GB)) {
            as(2);
            assertThatThrownBy(() -> space.reserve(1)).isInstanceOf(UploadSpaceException.class);
        }
        space.reserve(9 * GB).close();
    }

    @Test
    @DisplayName("what an upload in progress has yet to write is counted once, and what it wrote is not counted twice")
    void countsWhatIsStillToCome() {
        var first = space.reserve(5 * GB);
        as(2);
        assertThatThrownBy(() -> space.reserve(4 * GB + 1)).isInstanceOf(UploadSpaceException.class);

        // 4 of its 5 GB have reached the disk.
        first.written(4 * GB);
        free.set(6 * GB);
        assertThatThrownBy(() -> space.reserve(4 * GB + 1)).isInstanceOf(UploadSpaceException.class);
        space.reserve(4 * GB).close();

        first.close();
        free.set(10 * GB);
        space.reserve(9 * GB).close();
    }

    @Test
    @DisplayName("a form is counted by the files the server writes for it")
    void countsAForm() throws IOException {
        try (var form = space.reserveForm(8 * MB)) {
            as(2);
            Files.write(directory.resolve("upload_a_1.tmp"), new byte[(int) (6 * MB)]);
            free.set(GB + 10 * MB);
            assertThatThrownBy(() -> space.reserve(8 * MB + 1)).isInstanceOf(UploadSpaceException.class);
            space.reserve(8 * MB).close();
        }
    }

    @Test
    @DisplayName("beside an upload of theirs a person's next one gets half of the room left; another person all of it")
    void leavesRoomForOthers() {
        try (var first = space.reserve(4 * GB)) {
            assertThatThrownBy(() -> space.reserve(5 * GB / 2 + 1)).isInstanceOf(UploadSpaceException.class).hasMessageContaining("half");
            space.reserve(5 * GB / 2).close();
            as(2);
            space.reserve(5 * GB).close();
        }
    }

    @Test
    @DisplayName("of many at the same moment only as many get in as fit")
    void atTheSameMoment() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger refused = new AtomicInteger();
        try (ExecutorService people = Executors.newFixedThreadPool(16)) {
            List<Future<UploadSpace.Reservation>> uploads = IntStream.range(0, 16).mapToObj(person -> people.submit(
                    (Callable<UploadSpace.Reservation>) () -> {
                        as(100 + person);
                        start.await();
                        try {
                            return space.reserve(2 * GB);
                        } catch (UploadSpaceException e) {
                            refused.incrementAndGet();
                            return null;
                        }
                    })).toList();
            start.countDown();
            for (var upload : uploads) {
                upload.get();
            }
        }
        assertThat(refused).as("9 GB of room, 2 GB each").hasValue(12);
    }

    @Test
    @DisplayName("a body with no length takes room as it comes, is cut off when there is no more, and leaves nothing")
    void aBodyOfUnknownLength() throws IOException {
        // A disk of 64 MB that fills as the body is written.
        space = new UploadSpace(directory, 0, () -> 2 * UploadSpace.STEP - sizeOfFiles());
        InputStream endless = new InputStream() {
            @Override
            public int read() {
                return 1;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                return length;
            }
        };
        assertThatThrownBy(() -> SpooledRequestBody.spool("a.bin", null, endless, -1, GB, space))
                .isInstanceOf(UploadSpaceException.class);
        assertThat(files()).isEmpty();

        // Received whole, it holds no more than it is.
        try (var body = SpooledRequestBody.spool("a.txt", null, new ByteArrayInputStream(new byte[1000]), -1, GB, space)) {
            as(2);
            assertThat(body.getSize()).isEqualTo(1000);
            space.reserve(2 * UploadSpace.STEP - 1000).close();
        }
        assertThat(files()).isEmpty();
    }

    @Test
    @DisplayName("a client that disconnects gives its room back and leaves no file")
    void aBrokenBody() throws IOException {
        InputStream broken = new InputStream() {
            private int left = 100;

            @Override
            public int read() throws IOException {
                if (left-- <= 0) {
                    throw new IOException("connection reset");
                }
                return 1;
            }
        };
        assertThatThrownBy(() -> SpooledRequestBody.spool("a.bin", null, broken, 9 * GB, 10 * GB, space))
                .isInstanceOf(IOException.class);
        assertThat(files()).isEmpty();
        space.reserve(9 * GB).close();
    }

    @Test
    @DisplayName("at the start the uploads a killed application left are removed, and nothing else in the directory")
    void removesWhatWasLeft() throws IOException {
        Path form = old("upload_x_1.tmp");
        Path body = old("v2-put-1.body");
        List<Path> kept = List.of(old("report.tmp"), old("s3.part"), directory.resolve("upload_x_2.tmp"));

        UploadTempFiles alone = tempFiles();
        Files.writeString(directory.resolve("upload_x_2.tmp"), "arriving since the start");
        alone.atStart();
        assertThat(form).doesNotExist();
        assertThat(body).doesNotExist();
        assertThat(kept).allSatisfy(file -> assertThat(file).exists());

        // Another application is using the directory: what it may be writing is left for a day.
        Path others = old("upload_y_1.tmp");
        UploadTempFiles second = tempFiles();
        second.atStart();
        assertThat(others).exists();
        Files.setLastModifiedTime(others, FileTime.from(Instant.now().minus(Duration.ofHours(25))));
        second.hourly();
        assertThat(others).doesNotExist();

        alone.release();
        second.release();
    }

    private UploadTempFiles tempFiles() throws IOException {
        return new UploadTempFiles(new UploadTempDirectory(directory.toString(), new MockServletContext()), Clock.systemUTC());
    }

    private Path old(String name) throws IOException {
        Path file = Files.writeString(directory.resolve(name), "left");
        return Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(Duration.ofHours(2))));
    }

    private long sizeOfFiles() {
        try {
            long size = 0;
            for (Path file : files()) {
                size += Files.size(file);
            }
            return size;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private List<Path> files() throws IOException {
        try (var files = Files.list(directory)) {
            return files.toList();
        }
    }
}

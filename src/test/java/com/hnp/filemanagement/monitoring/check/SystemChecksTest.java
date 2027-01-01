package com.hnp.filemanagement.monitoring.check;

import com.hnp.filemanagement.content.ContentSearchProperties;
import com.hnp.filemanagement.content.ContentWorker;
import com.hnp.filemanagement.content.FileContentRepository;
import com.hnp.filemanagement.monitoring.CheckResult;
import com.hnp.filemanagement.monitoring.CheckResult.State;
import com.hnp.filemanagement.monitoring.MonitoringProperties;
import com.hnp.filemanagement.monitoring.Problem;
import com.hnp.filemanagement.monitoring.Severity;
import com.hnp.filemanagement.report.ReportFormat;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.web.UiMessages;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.health.contributor.Health;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What each check of roadmap 13.8 calls a problem, and what it does not. */
class SystemChecksTest {

    private static final Instant NOW = Instant.parse("2026-12-24T08:00:00Z");
    private static final long GB = 1L << 30;

    private final JalaliDate jalali = new JalaliDate(Clock.fixed(NOW, ZoneId.of("Asia/Tehran")));
    private final UiMessages messages = messages();
    private final ReportFormat format = new ReportFormat(messages, jalali);

    // ------------------------------------------------------------------ the disk

    @Test
    @DisplayName("disk: little left is a warning, less is critical; two directories on one disk are one; one that cannot be asked is said")
    void disk() {
        Map<String, Path> directories = new LinkedHashMap<>();
        directories.put("storage", Path.of("s"));
        directories.put("temp", Path.of("t"));
        directories.put("log", Path.of("l"));
        MonitoringProperties properties = MonitoringProperties.defaults();

        CheckResult well = disk(directories, properties, directory -> new DiskCheck.Space("one", 100 * GB, 15 * GB));
        assertThat(well.problems()).isEmpty();
        assertThat(well.readings()).singleElement().satisfies(r -> assertThat(r.state()).isEqualTo(State.OK));
        assertThat(well.measures()).extracting(CheckResult.Measure::part).containsOnly("storage");

        CheckResult low = disk(directories, properties, directory -> switch (directory.toString()) {
            case "s" -> new DiskCheck.Space("files", 100 * GB, 14 * GB);
            case "t" -> new DiskCheck.Space("other", 100 * GB, 4 * GB);
            default -> throw new IOException("gone");
        });
        assertThat(low.problems()).extracting(Problem::part).containsExactly("storage", "temp", "log");
        assertThat(low.problems()).extracting(Problem::severity).containsExactly(Severity.WARNING, Severity.CRITICAL, Severity.WARNING);
        assertThat(low.problems().getFirst().detail()).contains("۱۴").doesNotContain("{");
        assertThat(low.readings()).extracting(CheckResult.Reading::state).containsExactly(State.WARNING, State.CRITICAL, State.WARNING);
    }

    @Test
    @DisplayName("disk: this machine's own disk answers")
    void theRealDisk(@TempDir Path directory) throws IOException {
        CheckResult result = disk(Map.of("temp", directory), MonitoringProperties.defaults(),
                path -> new DiskCheck.Space(Files.getFileStore(path), Files.getFileStore(path).getTotalSpace(), Files.getFileStore(path).getUsableSpace()));
        assertThat(result.measures()).hasSize(2).allSatisfy(m -> assertThat(m.value()).isPositive());
    }

    private CheckResult disk(Map<String, Path> directories, MonitoringProperties properties, DiskCheck.Disks disks) {
        return new DiskCheck(directories, disks, properties, format, messages).look(NOW);
    }

    // ------------------------------------------------------------------ the storage

    @Test
    @DisplayName("storage: not answering is critical")
    void storage() {
        assertThat(new StorageCheck(() -> Health.up().build(), messages).look(NOW).problems()).isEmpty();
        assertThat(new StorageCheck(() -> Health.down().build(), messages).look(NOW).problems())
                .singleElement().satisfies(p -> assertThat(p.severity()).isEqualTo(Severity.CRITICAL));
    }

    // ------------------------------------------------------------------ the errors

    @Test
    @DisplayName("errors: a share of the last minutes' requests and a number of them, both; the probes and the older minutes left out")
    void errors() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ErrorRateCheck check = new ErrorRateCheck(registry, MonitoringProperties.defaults(), format, messages);
        requests(registry, "/files", "SERVER_ERROR", 500);
        assertThat(check.look(NOW).problems()).as("before the first look: not of these minutes").isEmpty();

        requests(registry, "/files", "SUCCESS", 100);
        requests(registry, "/files", "SERVER_ERROR", 9);
        requests(registry, "/actuator/health/readiness", "SERVER_ERROR", 50);
        assertThat(check.look(NOW.plusSeconds(60)).problems()).as("nine are too few").isEmpty();
        requests(registry, "/s3/{bucket}", "SERVER_ERROR", 1);
        assertThat(check.look(NOW.plusSeconds(120)).problems()).singleElement()
                .satisfies(p -> assertThat(p.detail()).contains("۱۰", "۱۱۰", "۹٪"));
        requests(registry, "/files", "SUCCESS", 200);
        assertThat(check.look(NOW.plusSeconds(180)).problems()).as("ten of 310 are under 5%").isEmpty();
        requests(registry, "/files", "SERVER_ERROR", 30);
        assertThat(check.look(NOW.plusSeconds(240)).problems()).hasSize(1);
        for (int minute = 5; minute <= 8; minute++) {
            assertThat(check.look(NOW.plusSeconds(60L * minute)).problems()).as("minute " + minute).hasSize(1);
        }
        assertThat(check.look(NOW.plusSeconds(600)).problems()).as("those minutes are over").isEmpty();
    }

    private static void requests(SimpleMeterRegistry registry, String uri, String outcome, int count) {
        Timer timer = registry.timer("http.server.requests", "uri", uri, "outcome", outcome);
        for (int i = 0; i < count; i++) {
            timer.record(Duration.ofMillis(5));
        }
    }

    // ------------------------------------------------------------------ the backup

    @Test
    @DisplayName("backup: the newest completed set counts, an unfinished one does not; none, too old or unreadable is a problem; unset is off")
    void backup(@TempDir Path directory) throws IOException {
        assertThat(backup("").readings()).singleElement().satisfies(r -> assertThat(r.state()).isEqualTo(State.OFF));
        assertThat(backup(directory.resolve("nothing here").toString()).problems()).hasSize(1);
        assertThat(backup(directory.toString()).problems()).hasSize(1);

        set(directory, "monday", 40);
        set(directory, "tuesday" + BackupCheck.UNFINISHED, 1);
        Files.createDirectory(directory.resolve("wednesday"));
        Files.writeString(directory.resolve("backup.log"), "a file, not a set");
        assertThat(backup(directory.toString()).problems()).as("40 hours old").hasSize(1);
        set(directory, "thursday", 25);
        CheckResult well = backup(directory.toString());
        assertThat(well.problems()).isEmpty();
        assertThat(well.measures()).singleElement().satisfies(m -> assertThat(m.value()).isEqualTo(25 * 3600));
    }

    private CheckResult backup(String directory) {
        return backup(directory, 0);
    }

    private CheckResult backup(String directory, Integer restoreMaxAgeDays) {
        return new BackupCheck(new MonitoringProperties(true, null, null, null, null, null, null, null, null, directory,
                null, restoreMaxAgeDays, null, null), jalali, format, messages).look(NOW);
    }

    @Test
    @DisplayName("backup: RESTORE-VERIFIED marker in completed sets is checked when restore-max-age-days > 0")
    void backupRestoreVerified(@TempDir Path directory) throws IOException {
        set(directory, "today", 2);
        // No RESTORE-VERIFIED yet -> warning on part "restore".
        CheckResult none = backup(directory.toString(), 35);
        assertThat(none.problems()).extracting(Problem::part).containsExactly("restore");

        // Marker inside an unfinished .partial set does not count.
        Path partial = Files.createDirectory(directory.resolve("partial" + BackupCheck.UNFINISHED));
        Files.writeString(partial.resolve(BackupCheck.COMPLETED), "");
        Path partialMarker = partial.resolve(BackupCheck.RESTORE_VERIFIED);
        Files.writeString(partialMarker, "ok");
        Files.setLastModifiedTime(partialMarker, FileTime.from(NOW.minus(Duration.ofDays(1))));
        assertThat(backup(directory.toString(), 35).problems()).extracting(Problem::part).containsExactly("restore");

        // Old marker (> 35 days) -> warning on part "restore" with backup.restore.age.seconds measure.
        Path marker = directory.resolve("today").resolve(BackupCheck.RESTORE_VERIFIED);
        Files.writeString(marker, "verified");
        Files.setLastModifiedTime(marker, FileTime.from(NOW.minus(Duration.ofDays(40))));
        CheckResult stale = backup(directory.toString(), 35);
        assertThat(stale.problems()).extracting(Problem::part).containsExactly("restore");
        assertThat(stale.measures()).extracting(CheckResult.Measure::name)
                .containsExactly("backup.age.seconds", "backup.restore.age.seconds");

        // Fresh marker (10 days) -> OK, no problems.
        Files.setLastModifiedTime(marker, FileTime.from(NOW.minus(Duration.ofDays(10))));
        CheckResult fresh = backup(directory.toString(), 35);
        assertThat(fresh.problems()).isEmpty();
        assertThat(fresh.measures()).extracting(CheckResult.Measure::name)
                .containsExactly("backup.age.seconds", "backup.restore.age.seconds");
    }

    private static void set(Path directory, String name, int hoursAgo) throws IOException {
        Path sums = Files.createDirectory(directory.resolve(name)).resolve(BackupCheck.COMPLETED);
        Files.writeString(sums, "");
        Files.setLastModifiedTime(sums, FileTime.from(NOW.minus(Duration.ofHours(hoursAgo))));
    }

    // ------------------------------------------------------------------ the reading

    @Test
    @DisplayName("reading: Tika away for a moment is none, for long is one; not running is one; a file waiting a day is one; off is off")
    void reading() {
        assertThat(reading(true, status(true, true, null), NOW.minusSeconds(60)).problems()).isEmpty();
        assertThat(reading(true, status(true, false, NOW.minusSeconds(60)), null).problems()).isEmpty();
        assertThat(reading(true, status(true, false, NOW.minusSeconds(16 * 60)), null).problems()).extracting(Problem::part).containsExactly("tika");
        assertThat(reading(true, status(false, true, null), null).problems()).extracting(Problem::part).containsExactly("stopped");
        assertThat(reading(true, status(true, true, null), NOW.minus(Duration.ofHours(25))).problems()).extracting(Problem::part).containsExactly("queue");
        assertThat(reading(false, status(false, true, null), NOW.minus(Duration.ofDays(9))).readings()).singleElement()
                .satisfies(r -> assertThat(r.state()).isEqualTo(State.OFF));
    }

    private CheckResult reading(boolean enabled, ContentWorker.Status status, Instant oldest) {
        ContentWorker worker = mock(ContentWorker.class);
        when(worker.status()).thenReturn(status);
        FileContentRepository repository = mock(FileContentRepository.class);
        when(repository.pending()).thenReturn(3L);
        when(repository.oldestPending()).thenReturn(Optional.ofNullable(oldest));
        ContentSearchProperties content = new ContentSearchProperties(true, null, new ContentSearchProperties.Extraction(enabled,
                null, null, null, null, null, null, null, null, null, null), null);
        return new ReadingCheck(worker, repository, content, MonitoringProperties.defaults(), jalali, format, messages).look(NOW);
    }

    private static ContentWorker.Status status(boolean running, boolean tika, Instant since) {
        return new ContentWorker.Status(running, null, tika, null, since, null, 0, null);
    }

    // ------------------------------------------------------------------ the settings

    @Test
    @DisplayName("settings out of range are brought into it, and the token is never printed")
    void settings() {
        MonitoringProperties odd = new MonitoringProperties(null, " secret ", 500, 95, -1, -1, 0, 0, 0, null, 0, -3, -5, 99999);
        assertThat(odd.enabled()).isTrue();
        assertThat(odd.metricsToken()).isEqualTo("secret");
        assertThat(odd.diskWarnPercent()).isEqualTo(90);
        assertThat(odd.diskCriticalPercent()).isEqualTo(90);
        assertThat(odd.errorMinimum()).isEqualTo(1);
        assertThat(odd.restoreMaxAgeDays()).isZero();
        assertThat(odd.remindHours()).isZero();
        assertThat(odd.toString()).doesNotContain("secret");
    }

    private static UiMessages messages() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        return new UiMessages(source);
    }
}

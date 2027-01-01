package com.hnp.filemanagement.monitoring.check;

import com.hnp.filemanagement.monitoring.CheckResult;
import com.hnp.filemanagement.monitoring.CheckResult.Measure;
import com.hnp.filemanagement.monitoring.CheckResult.Reading;
import com.hnp.filemanagement.monitoring.CheckResult.State;
import com.hnp.filemanagement.monitoring.MonitoringProperties;
import com.hnp.filemanagement.monitoring.Problem;
import com.hnp.filemanagement.monitoring.Severity;
import com.hnp.filemanagement.monitoring.SystemCheck;
import com.hnp.filemanagement.report.ReportFormat;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Whether last night's backup happened and whether a restore drill has been verified recently
 * (issue 189). The backup is a script of the operators' that runs outside the application
 * (docs/backup.md), so what is watched is what it leaves: a directory per completed set, holding the
 * {@code SHA256SUMS} the script writes last, and a {@code RESTORE-VERIFIED} marker written into a
 * completed set directory once a restore drill passes; one still being written, or given up, is
 * named {@code *.partial} and does not count.
 */
@Component
public class BackupCheck implements SystemCheck {

    private static final Logger logger = LoggerFactory.getLogger(BackupCheck.class);

    static final String COMPLETED = "SHA256SUMS";
    static final String RESTORE_VERIFIED = "RESTORE-VERIFIED";
    static final String UNFINISHED = ".partial";

    private record Markers(Optional<Instant> newestBackup, Optional<Instant> newestRestore) {
    }

    private final MonitoringProperties properties;
    private final JalaliDate jalali;
    private final ReportFormat format;
    private final UiMessages messages;

    public BackupCheck(MonitoringProperties properties, JalaliDate jalali, ReportFormat format, UiMessages messages) {
        this.properties = properties;
        this.jalali = jalali;
        this.format = format;
        this.messages = messages;
    }

    @Override
    public String key() {
        return "backup";
    }

    @Override
    public CheckResult look(Instant now) {
        if (properties.backupDirectory().isEmpty()) {
            return CheckResult.off(messages.get("monitoring.backup.off"));
        }
        Markers markers;
        try {
            markers = scan(Path.of(properties.backupDirectory()));
        } catch (IOException | DirectoryIteratorException | InvalidPathException | SecurityException e) {
            logger.warn("monitoring: the backup directory cannot be read: {}", e.toString());
            return wrong(messages.get("monitoring.backup.unreadable"), List.of());
        }
        if (markers.newestBackup().isEmpty()) {
            return wrong(messages.get("monitoring.backup.none"), List.of());
        }

        List<Reading> readings = new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        List<Measure> measures = new ArrayList<>();

        Instant latestBackup = markers.newestBackup().get();
        Duration age = Duration.between(latestBackup, now);
        measures.add(new Measure("backup.age.seconds", null, Math.max(0, age.toSeconds())));
        String at = jalali.format(latestBackup);
        if (age.compareTo(Duration.ofHours(properties.backupMaxAgeHours())) > 0) {
            Problem problem = new Problem("missing", Severity.WARNING,
                    messages.get("monitoring.backup.old", at, format.count(properties.backupMaxAgeHours())));
            readings.add(CheckResult.readingOf(problem));
            problems.add(problem);
        } else {
            readings.add(new Reading(State.OK, messages.get("monitoring.backup.last", at)));
        }

        if (properties.restoreMaxAgeDays() > 0) {
            if (markers.newestRestore().isEmpty()) {
                Problem problem = new Problem("restore", Severity.WARNING, messages.get("monitoring.backup.restoreNone"));
                readings.add(CheckResult.readingOf(problem));
                problems.add(problem);
            } else {
                Instant latestRestore = markers.newestRestore().get();
                Duration restoreAge = Duration.between(latestRestore, now);
                measures.add(new Measure("backup.restore.age.seconds", null, Math.max(0, restoreAge.toSeconds())));
                String restoreAt = jalali.format(latestRestore);
                if (restoreAge.compareTo(Duration.ofDays(properties.restoreMaxAgeDays())) > 0) {
                    Problem problem = new Problem("restore", Severity.WARNING,
                            messages.get("monitoring.backup.restoreOld", restoreAt, format.count(properties.restoreMaxAgeDays())));
                    readings.add(CheckResult.readingOf(problem));
                    problems.add(problem);
                } else {
                    readings.add(new Reading(State.OK, messages.get("monitoring.backup.restoreLast", restoreAt)));
                }
            }
        }
        return new CheckResult(readings, problems, measures);
    }

    private static CheckResult wrong(String detail, List<Measure> measures) {
        Problem problem = new Problem("missing", Severity.WARNING, detail);
        return new CheckResult(List.of(CheckResult.readingOf(problem)), List.of(problem), measures);
    }

    private static Markers scan(Path directory) throws IOException {
        Instant newestBackup = null;
        Instant newestRestore = null;
        try (DirectoryStream<Path> sets = Files.newDirectoryStream(directory)) {
            for (Path set : sets) {
                Path sums = set.resolve(COMPLETED);
                if (set.getFileName().toString().endsWith(UNFINISHED) || !Files.isRegularFile(sums)) {
                    continue;
                }
                Instant completed = Files.getLastModifiedTime(sums).toInstant();
                if (newestBackup == null || completed.isAfter(newestBackup)) {
                    newestBackup = completed;
                }
                Path verified = set.resolve(RESTORE_VERIFIED);
                if (Files.isRegularFile(verified)) {
                    Instant verifiedAt = Files.getLastModifiedTime(verified).toInstant();
                    if (newestRestore == null || verifiedAt.isAfter(newestRestore)) {
                        newestRestore = verifiedAt;
                    }
                }
            }
        }
        return new Markers(Optional.ofNullable(newestBackup), Optional.ofNullable(newestRestore));
    }
}

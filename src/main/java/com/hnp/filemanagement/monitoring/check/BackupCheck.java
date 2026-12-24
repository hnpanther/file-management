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
import java.util.List;
import java.util.Optional;

/**
 * Whether last night's backup happened. The backup is a script of the operators' that runs outside the application
 * (docs/backup.md), so what is watched is what it leaves: a directory per completed set, holding the {@code SHA256SUMS}
 * the script writes last; one still being written, or given up, is named {@code *.partial} and does not count. Missing,
 * too old or unreadable are one thing here: nobody can say there is a backup.
 */
@Component
public class BackupCheck implements SystemCheck {

    private static final Logger logger = LoggerFactory.getLogger(BackupCheck.class);

    static final String COMPLETED = "SHA256SUMS";
    static final String UNFINISHED = ".partial";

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
        Optional<Instant> newest;
        try {
            newest = newestIn(Path.of(properties.backupDirectory()));
        } catch (IOException | DirectoryIteratorException | InvalidPathException | SecurityException e) {
            logger.warn("monitoring: the backup directory cannot be read: {}", e.toString());
            return wrong(messages.get("monitoring.backup.unreadable"), List.of());
        }
        if (newest.isEmpty()) {
            return wrong(messages.get("monitoring.backup.none"), List.of());
        }
        Duration age = Duration.between(newest.get(), now);
        List<Measure> measures = List.of(new Measure("backup.age.seconds", null, Math.max(0, age.toSeconds())));
        String at = jalali.format(newest.get());
        if (age.compareTo(Duration.ofHours(properties.backupMaxAgeHours())) > 0) {
            return wrong(messages.get("monitoring.backup.old", at, format.count(properties.backupMaxAgeHours())), measures);
        }
        return new CheckResult(List.of(new Reading(State.OK, messages.get("monitoring.backup.last", at))), List.of(), measures);
    }

    private static CheckResult wrong(String detail, List<Measure> measures) {
        Problem problem = new Problem("missing", Severity.WARNING, detail);
        return new CheckResult(List.of(CheckResult.readingOf(problem)), List.of(problem), measures);
    }

    private static Optional<Instant> newestIn(Path directory) throws IOException {
        Instant newest = null;
        try (DirectoryStream<Path> sets = Files.newDirectoryStream(directory)) {
            for (Path set : sets) {
                Path sums = set.resolve(COMPLETED);
                if (set.getFileName().toString().endsWith(UNFINISHED) || !Files.isRegularFile(sums)) {
                    continue;
                }
                Instant completed = Files.getLastModifiedTime(sums).toInstant();
                if (newest == null || completed.isAfter(newest)) {
                    newest = completed;
                }
            }
        }
        return Optional.ofNullable(newest);
    }
}

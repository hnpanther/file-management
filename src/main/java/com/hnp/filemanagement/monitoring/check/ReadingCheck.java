package com.hnp.filemanagement.monitoring.check;

import com.hnp.filemanagement.content.ContentSearchProperties;
import com.hnp.filemanagement.content.ContentWorker;
import com.hnp.filemanagement.content.FileContentRepository;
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
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The reading of files' contents for the search (roadmap 11.2): that it runs, that Tika answers, and that no new file has
 * waited too long. A warning at worst - everything but finding a new file by its contents goes on without it.
 */
@Component
public class ReadingCheck implements SystemCheck {

    private final ContentWorker worker;
    private final FileContentRepository repository;
    private final ContentSearchProperties content;
    private final MonitoringProperties properties;
    private final JalaliDate jalali;
    private final ReportFormat format;
    private final UiMessages messages;

    public ReadingCheck(ContentWorker worker, FileContentRepository repository, ContentSearchProperties content,
                        MonitoringProperties properties, JalaliDate jalali, ReportFormat format, UiMessages messages) {
        this.worker = worker;
        this.repository = repository;
        this.content = content;
        this.properties = properties;
        this.jalali = jalali;
        this.format = format;
        this.messages = messages;
    }

    @Override
    public String key() {
        return "reading";
    }

    @Override
    public CheckResult look(Instant now) {
        if (!content.extraction().enabled()) {
            return CheckResult.off(messages.get("monitoring.reading.off"));
        }
        ContentWorker.Status status = worker.status();
        long pending = repository.pending();
        Optional<Instant> oldest = repository.oldestPending();
        List<Problem> problems = new ArrayList<>();
        if (!status.running()) {
            problems.add(warning("stopped", messages.get("monitoring.reading.stopped")));
        } else if (!status.tikaReachable() && status.problemSince() != null
                && !status.problemSince().isAfter(now.minus(Duration.ofMinutes(properties.tikaDownMinutes())))) {
            problems.add(warning("tika", messages.get("monitoring.reading.tikaDown", jalali.format(status.problemSince()))));
        }
        if (oldest.isPresent() && oldest.get().isBefore(now.minus(Duration.ofHours(properties.readingStuckHours())))) {
            problems.add(warning("queue", messages.get("monitoring.reading.stuck", jalali.format(oldest.get()))));
        }
        List<Reading> readings = new ArrayList<>(problems.stream().map(CheckResult::readingOf).toList());
        readings.add(new Reading(State.OK, messages.get("monitoring.reading.pending", format.count(pending))));
        return new CheckResult(readings, problems, List.of(
                new Measure("reading.pending", null, pending),
                new Measure("reading.oldest.age.seconds", null, oldest.map(at -> Math.max(0, Duration.between(at, now).toSeconds())).orElse(0L)),
                new Measure("reading.tika.up", null, status.running() && status.tikaReachable() ? 1 : 0)));
    }

    private static Problem warning(String part, String detail) {
        return new Problem(part, Severity.WARNING, detail);
    }
}

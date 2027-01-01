package com.hnp.filemanagement.monitoring.check;

import com.hnp.filemanagement.monitoring.CheckResult;
import com.hnp.filemanagement.monitoring.CheckResult.Measure;
import com.hnp.filemanagement.monitoring.CheckResult.Reading;
import com.hnp.filemanagement.monitoring.CheckResult.State;
import com.hnp.filemanagement.monitoring.Problem;
import com.hnp.filemanagement.monitoring.Severity;
import com.hnp.filemanagement.monitoring.SystemCheck;
import com.hnp.filemanagement.report.ReportFormat;
import com.hnp.filemanagement.shared.util.JalaliDate;
import com.hnp.filemanagement.shared.web.UiMessages;
import com.hnp.filemanagement.storage.BlobRemovals;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Watches the deferred blob-removal queue ({@code storage_removal}, issue 190): rows waiting within
 * their configured delay window are normal, while any row still unfinished more than 24 hours past
 * its {@code due_at} raises a warning so an operator notices a failing or wedged storage delete.
 */
@Component
public class RemovalCheck implements SystemCheck {

    static final Duration OVERDUE_AFTER = Duration.ofHours(24);

    private final BlobRemovals removals;
    private final JalaliDate jalali;
    private final ReportFormat format;
    private final UiMessages messages;

    public RemovalCheck(BlobRemovals removals, JalaliDate jalali, ReportFormat format, UiMessages messages) {
        this.removals = removals;
        this.jalali = jalali;
        this.format = format;
        this.messages = messages;
    }

    @Override
    public String key() {
        return "removal";
    }

    @Override
    public CheckResult look(Instant now) {
        long waiting = removals.countWaiting();
        List<Measure> measures = List.of(new Measure("storage.removal.pending", null, waiting));
        Optional<Instant> overdue = removals.oldestDueBefore(now.minus(OVERDUE_AFTER));
        if (overdue.isPresent()) {
            Problem problem = new Problem("overdue", Severity.WARNING,
                    messages.get("monitoring.removal.overdue", format.count(waiting), jalali.format(overdue.get())));
            return new CheckResult(List.of(CheckResult.readingOf(problem)), List.of(problem), measures);
        }
        return new CheckResult(
                List.of(new Reading(State.OK, messages.get("monitoring.removal.ok", format.count(waiting)))),
                List.of(), measures);
    }
}

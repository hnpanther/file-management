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
import com.hnp.filemanagement.shared.web.UiMessages;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * The share of requests answered with a 5xx over the last minutes, from the server's own request timer
 * ({@code http.server.requests}). The probes are not counted: a readiness that says "down" answers 503 as it should.
 */
@Component
public class ErrorRateCheck implements SystemCheck {

    private static final String REQUESTS = "http.server.requests";

    /** Every request and every failed one since the start, as they were at a look. */
    private record Counted(Instant at, long requests, long failed) {
    }

    private final MeterRegistry registry;
    private final MonitoringProperties properties;
    private final ReportFormat format;
    private final UiMessages messages;
    private final Deque<Counted> counts = new ArrayDeque<>();

    public ErrorRateCheck(MeterRegistry registry, MonitoringProperties properties, ReportFormat format, UiMessages messages) {
        this.registry = registry;
        this.properties = properties;
        this.format = format;
        this.messages = messages;
    }

    @Override
    public String key() {
        return "errors";
    }

    @Override
    public synchronized CheckResult look(Instant now) {
        Counted latest = count(now);
        // The newest look at least a window ago is what to compare with; before there is one, the oldest there is.
        Instant from = now.minus(Duration.ofMinutes(properties.errorWindowMinutes()));
        Counted before = counts.pollFirst();
        while (!counts.isEmpty() && !counts.peekFirst().at().isAfter(from)) {
            before = counts.pollFirst();
        }
        if (before == null) {
            before = latest;
        }
        counts.addFirst(before);
        if (before != latest) {
            counts.addLast(latest);
        }
        long requests = latest.requests() - before.requests();
        long failed = latest.failed() - before.failed();
        double percent = requests <= 0 ? 0 : 100.0 * failed / requests;
        Object[] said = {format.count(failed), format.count(requests), format.count(Math.round(percent)),
                format.count(properties.errorWindowMinutes())};
        List<Measure> measures = List.of(new Measure("requests.failed.percent", null, percent));
        if (failed >= properties.errorMinimum() && percent >= properties.errorPercent()) {
            Problem many = new Problem("rate", Severity.WARNING, messages.get("monitoring.errors.many", said));
            return new CheckResult(List.of(CheckResult.readingOf(many)), List.of(many), measures);
        }
        return new CheckResult(List.of(new Reading(State.OK, messages.get("monitoring.errors.few", said))), List.of(), measures);
    }

    private Counted count(Instant now) {
        long requests = 0;
        long failed = 0;
        for (Timer timer : registry.find(REQUESTS).timers()) {
            String uri = timer.getId().getTag("uri");
            if (uri != null && uri.startsWith("/actuator")) {
                continue;
            }
            requests += timer.count();
            if ("SERVER_ERROR".equals(timer.getId().getTag("outcome"))) {
                failed += timer.count();
            }
        }
        return new Counted(now, requests, failed);
    }
}

package com.hnp.filemanagement.monitoring;

import com.hnp.filemanagement.monitoring.CheckResult.Measure;
import com.hnp.filemanagement.monitoring.CheckResult.Reading;
import com.hnp.filemanagement.monitoring.CheckResult.State;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Looks at the application once a minute (roadmap 13.8): asks every {@link SystemCheck}, hands what is wrong to
 * {@link SystemAlerts} and the numbers to {@link SystemGauges}, and keeps the last look for the page.
 *
 * <p>On a thread of its own, not the scheduler's: a share that hangs when its free space is asked would hold up every
 * nightly job, and a nightly job that takes an hour would hold up this. One check failing - the database away, say -
 * stops neither the others nor the next look.
 */
@Component
public class SystemMonitor implements SmartLifecycle {

    private static final Logger logger = LoggerFactory.getLogger(SystemMonitor.class);
    private static final Duration EVERY = Duration.ofMinutes(1);
    private static final Duration CLEAN_EVERY = Duration.ofDays(1);

    /** What a check found, as the page shows it. */
    public record Section(String key, List<Reading> readings) {
    }

    /** One look at everything. */
    public record Look(Instant at, List<Section> sections) {
    }

    private final List<SystemCheck> checks;
    private final SystemAlerts alerts;
    private final SystemGauges gauges;
    private final UiMessages messages;
    private final MonitoringProperties properties;
    private final Clock clock;

    private volatile Look last;
    private Instant cleaned = Instant.EPOCH;
    private ScheduledExecutorService thread;

    public SystemMonitor(List<SystemCheck> checks, SystemAlerts alerts, SystemGauges gauges, UiMessages messages,
                         MonitoringProperties properties, Clock clock) {
        Set<String> keys = new HashSet<>();
        checks.forEach(check -> {
            if (!keys.add(check.key())) {
                throw new IllegalStateException("two checks are named " + check.key());
            }
        });
        this.checks = List.copyOf(checks);
        this.alerts = alerts;
        this.gauges = gauges;
        this.messages = messages;
        this.properties = properties;
        this.clock = clock;
    }

    /** The last look; empty before the first, or when monitoring is off. */
    public Optional<Look> last() {
        return Optional.ofNullable(last);
    }

    /** Looks now. */
    public synchronized Look look() {
        Instant now = Instant.now(clock);
        List<Section> sections = new ArrayList<>();
        for (SystemCheck check : checks) {
            sections.add(new Section(check.key(), look(check, now)));
        }
        if (cleaned.isBefore(now.minus(CLEAN_EVERY))) {
            alerts.removeOld(now);
            cleaned = now;
        }
        gauges.publish("monitor", List.of(new Measure("monitoring.last.look.time.seconds", null, now.getEpochSecond())));
        return last = new Look(now, List.copyOf(sections));
    }

    private List<Reading> look(SystemCheck check, Instant now) {
        CheckResult result;
        try {
            result = check.look(now);
        } catch (RuntimeException e) {
            logger.error("monitoring: the check {} could not look", check.key(), e);
            gauges.publish(check.key(), List.of());
            return List.of(new Reading(State.WARNING, messages.get("monitoring.checkFailed")));
        }
        List<Measure> measures = new ArrayList<>(result.measures());
        measures.add(new Measure("alerts", check.key(), result.problems().size()));
        gauges.publish(check.key(), measures);
        alerts.settle(check.key(), result.problems(), now);
        return result.readings();
    }

    // ------------------------------------------------------------------ the thread

    @Override
    public synchronized void start() {
        if (!properties.enabled()) {
            logger.info("monitoring: off (filemanagement.monitoring.enabled)");
            return;
        }
        thread = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("system-monitor").factory());
        thread.scheduleWithFixedDelay(this::lookOrLog, 30, EVERY.toSeconds(), TimeUnit.SECONDS);
    }

    private void lookOrLog() {
        try {
            look();
        } catch (RuntimeException e) {
            // An exception out of a scheduled task ends it for good.
            logger.error("monitoring: this look failed; the next is in a minute", e);
        }
    }

    @Override
    public void stop() {
        ScheduledExecutorService running = thread;
        if (running != null) {
            running.shutdownNow();
            thread = null;
        }
    }

    @Override
    public boolean isRunning() {
        return thread != null;
    }
}

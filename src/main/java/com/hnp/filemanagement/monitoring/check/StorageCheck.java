package com.hnp.filemanagement.monitoring.check;

import com.hnp.filemanagement.monitoring.CheckResult;
import com.hnp.filemanagement.monitoring.CheckResult.Measure;
import com.hnp.filemanagement.monitoring.CheckResult.Reading;
import com.hnp.filemanagement.monitoring.CheckResult.State;
import com.hnp.filemanagement.monitoring.Problem;
import com.hnp.filemanagement.monitoring.Severity;
import com.hnp.filemanagement.monitoring.SystemCheck;
import com.hnp.filemanagement.shared.web.UiMessages;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/** Whether the files' store answers - the bucket, or the directory - as readiness asks it (issue 104). */
@Component
public class StorageCheck implements SystemCheck {

    private final HealthIndicator store;
    private final UiMessages messages;

    public StorageCheck(@Qualifier("blobStoreHealthIndicator") HealthIndicator store, UiMessages messages) {
        this.store = store;
        this.messages = messages;
    }

    @Override
    public String key() {
        return "storage";
    }

    @Override
    public CheckResult look(Instant now) {
        if (Status.UP.equals(store.health().getStatus())) {
            return new CheckResult(List.of(new Reading(State.OK, messages.get("monitoring.storage.up"))), List.of(),
                    List.of(new Measure("storage.up", null, 1)));
        }
        Problem down = new Problem("down", Severity.CRITICAL, messages.get("monitoring.storage.down"));
        return new CheckResult(List.of(CheckResult.readingOf(down)), List.of(down), List.of(new Measure("storage.up", null, 0)));
    }
}

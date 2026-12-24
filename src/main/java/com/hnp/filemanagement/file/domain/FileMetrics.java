package com.hnp.filemanagement.file.domain;

import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Locale;

/**
 * How many files come in, how large, and how many go out, by which way in or out (issue 41, roadmap 13.8). How long each takes is
 * the server's own request timer, {@code http.server.requests}, by address; what the store takes of it is
 * {@code filemanagement.storage.operations}. Never whose file it was, or what it is called.
 */
@Component
public class FileMetrics {

    static final String UPLOADED = "filemanagement.uploads";
    static final String DOWNLOADED = "filemanagement.downloads";
    /** What the application writes by itself: outside a request. */
    private static final String OWN = "internal";

    private final MeterRegistry registry;

    public FileMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    /** A revision was stored: counted when its transaction commits, and not at all if it does not. */
    void uploaded(long bytes) {
        UploadChannel channel = UploadChannel.current();
        DistributionSummary summary = DistributionSummary.builder(UPLOADED).baseUnit("bytes")
                .tag("channel", channel == null ? OWN : channel.name().toLowerCase(Locale.ROOT)).register(registry);
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            summary.record(bytes);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                summary.record(bytes);
            }
        });
    }

    /** A download began to be sent. */
    public void downloaded(DownloadChannel channel) {
        registry.counter(DOWNLOADED, "channel", channel.name().toLowerCase(Locale.ROOT)).increment();
    }
}

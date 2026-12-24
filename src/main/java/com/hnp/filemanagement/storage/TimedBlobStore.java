package com.hnp.filemanagement.storage;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.core.io.Resource;

import java.io.InputStream;
import java.util.function.Supplier;

/**
 * The store of the installation, timed (issue 41, roadmap 13.8): {@code filemanagement.storage.operations}, by
 * {@code operation}, by {@code backend} and by whether it went well. A {@code put} is the whole of the writing; an
 * {@code open} is until the first byte can be read - the sending is the request's own time.
 */
public final class TimedBlobStore implements BlobStore {

    static final String OPERATIONS = "filemanagement.storage.operations";

    private final BlobStore store;
    private final String backend;
    private final MeterRegistry registry;

    public TimedBlobStore(BlobStore store, String backend, MeterRegistry registry) {
        this.store = store;
        this.backend = backend;
        this.registry = registry;
    }

    /** The store itself, for what the port does not promise: whether it can be reached. */
    BlobStore store() {
        return store;
    }

    @Override
    public StoredBlob put(StorageKey key, InputStream data) {
        return timed("put", () -> store.put(key, data));
    }

    @Override
    public Resource open(StorageKey key) {
        return timed("open", () -> store.open(key));
    }

    @Override
    public boolean exists(StorageKey key) {
        return timed("exists", () -> store.exists(key));
    }

    @Override
    public void delete(StorageKey key) {
        timed("delete", () -> {
            store.delete(key);
            return null;
        });
    }

    @Override
    public void deleteDirectory(String prefix) {
        timed("deleteDirectory", () -> {
            store.deleteDirectory(prefix);
            return null;
        });
    }

    private <T> T timed(String operation, Supplier<T> what) {
        Timer.Sample sample = Timer.start(registry);
        String outcome = "error";
        try {
            T result = what.get();
            outcome = "success";
            return result;
        } finally {
            sample.stop(registry.timer(OPERATIONS, "operation", operation, "backend", backend, "outcome", outcome));
        }
    }
}

package com.hnp.filemanagement.storage;

/** The store the application was started on, from behind the timing every one is wrapped in ({@link TimedBlobStore}). */
public final class StoreBehind {

    private StoreBehind() {
    }

    public static BlobStore of(BlobStore bean) {
        return ((TimedBlobStore) bean).store();
    }
}

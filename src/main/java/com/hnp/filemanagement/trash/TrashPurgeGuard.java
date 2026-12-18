package com.hnp.filemanagement.trash;

import java.util.Optional;

/**
 * Extension point allowing downstream modules (such as IMS evidence/template links) to prevent
 * permanent deletion from the recycle bin without introducing any reverse dependency from
 * {@code trash} onto those modules (roadmap 8.15, DMS-INT-07).
 */
public interface TrashPurgeGuard {

    /**
     * Returns a human-readable refusal reason if the given {@code file_info} row is still referenced
     * by an external module and must not be permanently purged.
     */
    Optional<String> reasonFileCannotBePurged(int fileInfoId);

    /**
     * Returns a human-readable refusal reason if the given {@code file_details} revision row is still
     * referenced by an external module and must not be permanently purged.
     */
    Optional<String> reasonRevisionCannotBePurged(int fileDetailsId);
}

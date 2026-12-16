package com.hnp.filemanagement.file.domain;

import java.time.Instant;

/**
 * Current check-out (lock) state of a file, safe to expose to the UI and REST callers (roadmap 13.4).
 */
public record FileLockDTO(
        boolean locked,
        Integer lockedById,
        String lockedByUsername,
        String lockedByFullName,
        Instant checkedOutAt,
        Instant expiresAt,
        String lockToken,
        String reason,
        boolean heldByCurrentUser) {

    public static FileLockDTO unlocked() {
        return new FileLockDTO(false, null, null, null, null, null, null, null, false);
    }
}

package com.hnp.filemanagement.retention;

import com.hnp.filemanagement.trash.TrashPurgeGuard;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Keeps in the recycle bin what a hold names or a rule still keeps (roadmap 13.5): a delete of it is refused already, so
 * this is for the hold or the rule made after the delete - which reaches the bin by where the file was deleted from.
 */
@Component
class RetentionPurgeGuard implements TrashPurgeGuard {

    private final RetentionProtection protection;

    RetentionPurgeGuard(RetentionProtection protection) {
        this.protection = protection;
    }

    @Override
    public Optional<String> reasonFileCannotBePurged(int fileInfoId) {
        return reason(protection.ofFile(fileInfoId));
    }

    @Override
    public Optional<String> reasonRevisionCannotBePurged(int fileDetailsId) {
        return reason(protection.ofRevision(fileDetailsId));
    }

    @Override
    public Optional<String> reasonFolderEntryCannotBePurged(int entryId, String holderPath) {
        return protection.reasonFolderPurgeWouldDropProtection(entryId, holderPath);
    }

    private static Optional<String> reason(RetentionProtection.Standing standing) {
        if (standing.onHold()) {
            return Optional.of("on legal hold");
        }
        return standing.kept() > 0 ? Optional.of("kept until " + standing.keptUntil()) : Optional.empty();
    }
}

package com.hnp.filemanagement.report.access.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * What an {@link AccessReview} signs off (roadmap 13.7, ISO 27001 A.5.18).
 */
public enum AccessReviewSubjectKind {
    OVERALL,
    ROLE,
    API_KEY,
    FOLDER,
    USER;

    public static Optional<AccessReviewSubjectKind> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(valueOf(raw.strip().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}

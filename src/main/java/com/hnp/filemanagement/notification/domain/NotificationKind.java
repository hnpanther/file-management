package com.hnp.filemanagement.notification.domain;

/**
 * Categories of in-app notifications (roadmap 13.3 + 8.15).
 */
public enum NotificationKind {
    TASK_ASSIGNED,
    DOCUMENT_REVIEW_REQUESTED,
    DOCUMENT_RETURNED,
    DOCUMENT_APPROVED,
    DOCUMENT_PUBLISHED,
    /** A file or a folder was given to the reader, themselves or through a role or their unit (roadmap 13.25). */
    ACCESS_GIVEN,
    SYSTEM
}

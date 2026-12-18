package com.hnp.filemanagement.notification.domain;

/**
 * Categories of in-app notifications (roadmap 13.3 + 8.15).
 */
public enum NotificationKind {
    TASK_ASSIGNED,
    TASK_SUBMITTED,
    TASK_VERIFIED,
    TASK_RETURNED,
    TASK_DELEGATED,
    TASK_EXTENSION_REQUESTED,
    TASK_EXTENSION_DECIDED,
    AUDIT_SUBMITTED,
    AUDIT_APPROVED,
    FINDING_SUBMITTED,
    FINDING_APPROVED,
    FINDING_RETURNED,
    CAPA_ASSIGNED,
    CAPA_STATUS_CHANGED,
    DOCUMENT_REVIEW_REQUESTED,
    DOCUMENT_PUBLISHED,
    SYSTEM
}

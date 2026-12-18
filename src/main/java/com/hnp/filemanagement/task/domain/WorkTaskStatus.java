package com.hnp.filemanagement.task.domain;

/**
 * Lifecycle states of a shared {@link WorkTask} (roadmap 8.15 WF-03..11).
 * Overdue is always computed against {@code Clock}, never stored as a state.
 */
public enum WorkTaskStatus {
    OPEN,
    IN_PROGRESS,
    SUBMITTED,
    VERIFIED,
    RETURNED,
    CANCELLED;

    public boolean isTerminal() {
        return this == VERIFIED || this == CANCELLED;
    }
}

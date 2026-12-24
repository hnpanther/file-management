package com.hnp.filemanagement.monitoring;

/** How bad a {@link Problem} is; in this order, the worse last. */
public enum Severity {
    /** Somebody should look today. */
    WARNING,
    /** Something does not work, or is about to stop. */
    CRITICAL
}

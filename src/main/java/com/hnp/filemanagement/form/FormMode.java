package com.hnp.filemanagement.form;

/** What a form does to a document that does not fit it. */
public enum FormMode {
    /** Kept, and as if it were not there: a file follows the next form above. */
    OFF,
    /** No form for the files from here down, whatever is above. */
    NONE,
    /** Accepted, and listed among those with a defect. */
    WARN,
    /** Refused on the web and API v1; accepted and listed from S3, the network drive and v2, which cannot ask. */
    REQUIRE
}

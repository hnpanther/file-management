package com.hnp.filemanagement.file.domain;

/**
 * A file the application made itself - a signed copy, a filled form, a report - rather than one that came in.
 * The size of a channel ({@link UploadChannel}) is not asked of it: a document just under the limit, signed, is
 * larger than what was uploaded, and could never be published. Everything else of the upload policy is.
 */
public interface GeneratedContent {
}

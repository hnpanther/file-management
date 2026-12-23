package com.hnp.filemanagement.file.domain;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * The server has no temporary room to receive this upload now (roadmap 13.21). Nothing is wrong with the file, and
 * room returns as other uploads end: a 503 with a {@code Retry-After}. The numbers are for the log.
 */
@ResponseStatus(code = HttpStatus.SERVICE_UNAVAILABLE)
public class UploadSpaceException extends RuntimeException {

    /** Uploads that hold gigabytes end in minutes, not seconds. */
    public static final int RETRY_AFTER_SECONDS = 60;

    public UploadSpaceException(String message) {
        super(message);
    }
}

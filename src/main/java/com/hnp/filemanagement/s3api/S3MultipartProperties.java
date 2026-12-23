package com.hnp.filemanagement.s3api;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Multipart upload on the S3 surface (roadmap 9.10 step 5, 2.14.0).
 *
 * @param expireHours    an upload not completed or aborted within this is removed, its parts with it
 *                       (S3MultipartSweeper); 24 by default
 * @param maxOpenUploads how many uploads one key may have in progress at once - each may hold up to
 *                       the server's upload cap in the upload temporary directory; 20 by default
 * @param keepAliveSeconds a completion that takes longer says so to its client this often, so it is
 *                       not given up ({@link S3KeepAlive}); 10 by default - the SDKs wait 30
 */
@Validated
@ConfigurationProperties(prefix = "filemanagement.s3-api.multipart")
public record S3MultipartProperties(@Min(1) @Max(720) Integer expireHours, @Min(1) @Max(1000) Integer maxOpenUploads,
                                    @Min(1) @Max(300) Integer keepAliveSeconds) {

    public S3MultipartProperties {
        expireHours = expireHours == null ? 24 : expireHours;
        maxOpenUploads = maxOpenUploads == null ? 20 : maxOpenUploads;
        keepAliveSeconds = keepAliveSeconds == null ? 10 : keepAliveSeconds;
    }
}

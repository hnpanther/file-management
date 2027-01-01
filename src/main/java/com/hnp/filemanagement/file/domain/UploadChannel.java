package com.hnp.filemanagement.file.domain;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.UrlPathHelper;

/**
 * The way a file comes in (roadmap 13.22), each with a largest size of its own if an administrator gives it one
 * ({@link UploadPolicyService}).
 *
 * <p>It is the address the request was sent to, the one that chose the handler - never a header or a field,
 * which a client could write as it likes. Read from the request rather than passed in, as
 * {@code ActingApiKey} is: a service that forgot to pass it on would be a way round the limit.
 */
public enum UploadChannel {
    /** The pages: the upload form, a new revision, the explorer. */
    WEB(""),
    API_V1("/api/v1/"),
    API_V2("/api/v2/"),
    /** The network drive, Office's saves included. */
    DAV("/dav/"),
    /** {@code /s3}, a multipart upload's parts together. */
    S3("/s3/"),
    /** What a person uploads in Document Control; not what it generates itself ({@link GeneratedContent}). */
    DOC_CONTROL("/document-control/");

    private final String path;

    UploadChannel(String path) {
        this.path = path;
    }

    /** Whether a person reads the answer; a program is answered 413, in the form its protocol has for it. */
    boolean isPage() {
        return this == WEB || this == DOC_CONTROL;
    }

    /** The channel of the request being served; null outside one - a job of the application's own. */
    static UploadChannel current() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? of(attributes.getRequest()) : null;
    }

    private static UploadChannel of(HttpServletRequest request) {
        // Decoded, as the handler was found by it: /%73%33/ is S3 too.
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        for (UploadChannel channel : values()) {
            if (channel != WEB && path.startsWith(channel.path)) {
                return channel;
            }
        }
        return WEB;
    }
}

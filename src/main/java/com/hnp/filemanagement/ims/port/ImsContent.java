package com.hnp.filemanagement.ims.port;

import org.springframework.core.io.InputStreamSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * The bytes of a file on their way through the IMS: where to read them and how many there are, never the bytes
 * themselves - an upload stays in its temporary file until it is copied to the storage (roadmap 13.21). It may be
 * opened more than once.
 */
public record ImsContent(long size, InputStreamSource source) {

    /** Bytes the application holds already: a document it made, a small image. */
    public static ImsContent of(byte[] bytes) {
        return new ImsContent(bytes.length, () -> new ByteArrayInputStream(bytes));
    }

    public InputStream open() throws IOException {
        return source.getInputStream();
    }

    /** Nothing was sent, or an empty file. */
    public static boolean isMissing(ImsContent content) {
        return content == null || content.size() == 0;
    }
}

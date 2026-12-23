package com.hnp.filemanagement.ims.core.web;

import com.hnp.filemanagement.ims.port.ImsContent;
import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;

/**
 * A file a person uploaded in the IMS. It stays where the server wrote it as it arrived and is read from there
 * (roadmap 13.21); a file above what the IMS takes is refused here, and asked about again as it is stored.
 */
@Component
public class ImsUploads {

    private final ImsDocumentPort documentPort;

    public ImsUploads(ImsDocumentPort documentPort) {
        this.documentPort = documentPort;
    }

    public ImsContent contentOf(MultipartFile file) {
        documentPort.requireUploadSize(file.getOriginalFilename(), file.getSize());
        return new ImsContent(file.getSize(), file);
    }

    /** A small file whole - an image kept in the database - and never more than a byte past {@code limit}. */
    public byte[] smallBytesOf(MultipartFile file, int limit) throws IOException {
        documentPort.requireUploadSize(file.getOriginalFilename(), file.getSize());
        try (InputStream in = file.getInputStream()) {
            return in.readNBytes(limit + 1);
        }
    }
}

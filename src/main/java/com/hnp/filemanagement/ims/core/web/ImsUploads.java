package com.hnp.filemanagement.ims.core.web;

import com.hnp.filemanagement.ims.port.ImsDocumentPort;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * Reads a file a person uploaded in the IMS. It is read whole, into memory, so its size is asked first: a file
 * above what the IMS takes costs no memory (roadmap 13.22). It is asked again as it is stored.
 */
@Component
public class ImsUploads {

    private final ImsDocumentPort documentPort;

    public ImsUploads(ImsDocumentPort documentPort) {
        this.documentPort = documentPort;
    }

    public byte[] bytesOf(MultipartFile file) throws IOException {
        documentPort.requireUploadSize(file.getOriginalFilename(), file.getSize());
        return file.getBytes();
    }
}

package com.hnp.filemanagement.file.domain;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;

/** Which way a file came in, by the address the request was sent to (roadmap 13.22). */
class UploadChannelTest {

    @AfterEach
    void noRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("each address is its channel, encoded or under a context path alike; anything else is the pages")
    void byAddress() {
        assertThat(at("", "/files/create")).isEqualTo(UploadChannel.WEB);
        assertThat(at("", "/api/v1/files")).isEqualTo(UploadChannel.API_V1);
        assertThat(at("", "/api/v2/docs/a.pdf")).isEqualTo(UploadChannel.API_V2);
        assertThat(at("", "/dav/Work/a.docx")).isEqualTo(UploadChannel.DAV);
        assertThat(at("", "/s3/docs/a.pdf")).isEqualTo(UploadChannel.S3);
        assertThat(at("", "/document-control/documents")).isEqualTo(UploadChannel.DOC_CONTROL);
        assertThat(at("/fm", "/fm/document-control/documents")).isEqualTo(UploadChannel.DOC_CONTROL);
        assertThat(at("", "/%73%33/docs/a.pdf")).as("the handler is found decoded, and so is this").isEqualTo(UploadChannel.S3);
    }

    @Test
    @DisplayName("nothing a client writes beside the address changes it; no request is no channel")
    void byNothingElse() {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/s3/docs/a.pdf");
        request.addHeader("X-Upload-Channel", "WEB");
        request.addHeader("X-Forwarded-Prefix", "/api/v1");
        request.addParameter("channel", "WEB");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        assertThat(UploadChannel.current()).isEqualTo(UploadChannel.S3);

        RequestContextHolder.resetRequestAttributes();
        assertThat(UploadChannel.current()).isNull();
    }

    private static UploadChannel at(String contextPath, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", uri);
        request.setContextPath(contextPath);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return UploadChannel.current();
    }
}

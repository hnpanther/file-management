package com.hnp.filemanagement.shared.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReturnToTest {

    @Test
    @DisplayName("only a page of the area is gone back to (issue 162)")
    void onlyWithinTheArea() {
        for (String fine : List.of("/document-control", "/document-control/inbox", "/document-control/documents/a-b?tab=x", "/document-control?x=1", "/document-control#top")) {
            assertThat(ReturnTo.within("/document-control", fine, "/home")).isEqualTo(fine);
        }
        for (String other : Arrays.asList(null, "", "/document-controlAnything", "/document-control/../logout", "/document-control/%2e%2e/logout", "//evil.example", "/document-control//evil",
                "https://evil.example/document-control", "/document-control/\\evil", "/document-control/a\r\nSet-Cookie: x", "/logout")) {
            assertThat(ReturnTo.within("/document-control", other, "/home")).as(String.valueOf(other)).isEqualTo("/home");
        }
    }
}

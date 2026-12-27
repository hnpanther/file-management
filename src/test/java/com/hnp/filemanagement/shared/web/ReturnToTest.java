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
        for (String fine : List.of("/ims", "/ims/inbox", "/ims/documents/a-b?tab=x", "/ims?x=1", "/ims#top")) {
            assertThat(ReturnTo.within("/ims", fine, "/home")).isEqualTo(fine);
        }
        for (String other : Arrays.asList(null, "", "/imsAnything", "/ims/../logout", "/ims/%2e%2e/logout", "//evil.example", "/ims//evil",
                "https://evil.example/ims", "/ims/\\evil", "/ims/a\r\nSet-Cookie: x", "/logout")) {
            assertThat(ReturnTo.within("/ims", other, "/home")).as(String.valueOf(other)).isEqualTo("/home");
        }
    }
}

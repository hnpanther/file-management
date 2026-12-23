package com.hnp.filemanagement.shared.web.csp;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;

/**
 * Takes the browsers' reports of what the policy stopped. Open to anybody - the sign-in page and a share link
 * report too - on a filter chain with no session, and it answers the same to everything: a report too long is
 * not read, and one that says nothing new is not logged ({@link CspReports}).
 */
@RestController
public class CspReportController {

    static final int LONGEST = 8 * 1024;

    private final CspReports reports;

    public CspReportController(CspReports reports) {
        this.reports = reports;
    }

    @PostMapping(ContentSecurityPolicy.REPORT_PATH)
    public ResponseEntity<Void> report(InputStream body) throws IOException {
        byte[] read = body.readNBytes(LONGEST + 1);
        if (read.length <= LONGEST) {
            reports.received(read);
        }
        return ResponseEntity.noContent().build();
    }
}

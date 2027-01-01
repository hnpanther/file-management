package com.hnp.filemanagement.doccontrol;

import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Component;

/**
 * Feature toggle guard for the IMS module (roadmap 8.13 #10).
 *
 * <p>Exposed as {@code @docControlNav} for Thymeleaf templates (e.g., {@code navbar.html}) and called by
 * every IMS controller so that disabling {@code filemanagement.document-control.enabled} cleanly returns 404 on
 * every IMS route without altering the core DMS.
 */
@Component("docControlNav")
public class DocControlFeatureGuard {

    private final DocControlProperties properties;

    public DocControlFeatureGuard(DocControlProperties properties) {
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.enabled();
    }

    public void requireEnabled() {
        if (!properties.enabled()) {
            throw new ResourceNotFoundException("IMS module is disabled");
        }
    }
}

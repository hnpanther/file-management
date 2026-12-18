package com.hnp.filemanagement.ims;

import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Component;

/**
 * Feature toggle guard for the IMS module (roadmap 8.13 #10).
 *
 * <p>Exposed as {@code @imsNav} for Thymeleaf templates (e.g., {@code navbar.html}) and called by
 * every IMS controller so that disabling {@code filemanagement.ims.enabled} cleanly returns 404 on
 * every IMS route without altering the core DMS.
 */
@Component("imsNav")
public class ImsFeatureGuard {

    private final ImsProperties properties;

    public ImsFeatureGuard(ImsProperties properties) {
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

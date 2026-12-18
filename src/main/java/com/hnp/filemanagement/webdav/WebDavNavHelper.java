package com.hnp.filemanagement.webdav;

import org.springframework.stereotype.Component;

/** Exposes WebDAV availability to Thymeleaf templates (e.g., {@code user/user-profile.html}). */
@Component("webdavNav")
public class WebDavNavHelper {

    private final WebDavProperties properties;

    public WebDavNavHelper(WebDavProperties properties) {
        this.properties = properties;
    }

    public boolean enabled() {
        return properties.enabled();
    }
}

package com.hnp.filemanagement.file.web;

import jakarta.servlet.MultipartConfigElement;
import org.apache.coyote.ContinueResponseTiming;
import org.apache.coyote.http11.AbstractHttp11Protocol;
import org.springframework.boot.servlet.autoconfigure.MultipartProperties;
import org.springframework.boot.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

/**
 * Forms are written to the same directory as every other upload ({@link UploadTempDirectory}). Tomcat takes a
 * relative one from a temporary directory of its own, not from where the application runs: a form went to the system
 * drive while the start said otherwise, and nobody looked at the room there (issue 143).
 */
@Configuration(proxyBeanMethods = false)
public class UploadMultipartConfig {

    @Bean
    MultipartConfigElement multipartConfigElement(MultipartProperties properties) {
        String location = properties.getLocation();
        if (location != null && !location.isBlank()) {
            properties.setLocation(Path.of(location).toAbsolutePath().normalize().toString());
        }
        return properties.createMultipartConfig();
    }

    /**
     * A client that asks before it sends ({@code Expect: 100-continue}: the S3 SDKs, curl) is told to go on once somebody
     * reads the body, not before anybody looked at the request. Told so at once, it was sending when the refusal came
     * and saw a broken connection instead of the reason.
     */
    @Bean
    WebServerFactoryCustomizer<ConfigurableTomcatWebServerFactory> continueOnceRead() {
        return factory -> factory.addConnectorCustomizers(connector -> {
            if (connector.getProtocolHandler() instanceof AbstractHttp11Protocol<?> http) {
                http.setContinueResponseTiming(ContinueResponseTiming.ON_REQUEST_BODY_READ.toString());
            }
        });
    }
}

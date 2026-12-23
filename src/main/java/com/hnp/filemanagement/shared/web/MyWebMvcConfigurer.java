package com.hnp.filemanagement.shared.web;

import com.hnp.filemanagement.shared.web.csp.ContentSecurityPolicy;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class MyWebMvcConfigurer implements WebMvcConfigurer {

    private final ContentSecurityPolicy contentSecurityPolicy;

    public MyWebMvcConfigurer(ContentSecurityPolicy contentSecurityPolicy) {
        this.contentSecurityPolicy = contentSecurityPolicy;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new LoggingInterceptor())
                // Sent by browsers by themselves, by the hundred; what one says is logged by CspReports.
                .excludePathPatterns(ContentSecurityPolicy.REPORT_PATH);
        registry.addInterceptor(contentSecurityPolicy);
    }
}

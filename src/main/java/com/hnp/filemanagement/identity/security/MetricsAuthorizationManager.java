package com.hnp.filemanagement.identity.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;

/**
 * Who reads the metrics (roadmap 13.8): whoever sends {@code Authorization: Bearer} and the token of
 * {@code filemanagement.monitoring.metrics-token} - a machine's, not an account's, and good for nothing else. No token is
 * set as shipped, and then nobody does: the metrics say how busy the service is and with what.
 */
@Component
public class MetricsAuthorizationManager implements AuthorizationManager<RequestAuthorizationContext> {

    private static final String SCHEME = "Bearer ";

    private final byte[] token;

    public MetricsAuthorizationManager(@Value("${filemanagement.monitoring.metrics-token:}") String token) {
        this.token = token.strip().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public AuthorizationResult authorize(Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
        String sent = context.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        boolean right = token.length > 0 && sent != null && sent.regionMatches(true, 0, SCHEME, 0, SCHEME.length())
                && MessageDigest.isEqual(token, sent.substring(SCHEME.length()).strip().getBytes(StandardCharsets.UTF_8));
        return new AuthorizationDecision(right);
    }
}

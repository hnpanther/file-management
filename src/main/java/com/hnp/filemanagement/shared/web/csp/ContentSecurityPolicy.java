package com.hnp.filemanagement.shared.web.csp;

import com.hnp.filemanagement.shared.web.csp.CspProperties.Mode;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.header.HeaderWriter;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * Tells the browser which scripts a page may run (roadmap 13.24): this application's own files, and the
 * scripts written in a page that carry this answer's {@link #nonce()}. A script somebody managed to put into
 * a page - in a file's name, a description, a document's metadata - has no nonce and does not run, whatever
 * escaping was forgotten. So neither does an {@code onclick} attribute, and Alpine is its CSP build, which
 * evaluates its expressions without {@code eval}: {@code docs/ui.md}, "What the content security policy asks of a page".
 *
 * <p>Styles stay open ({@code 'unsafe-inline'}): Alpine and Select2 write {@code style} attributes, and a
 * style runs nothing.
 *
 * <p>A page writes the nonce as {@code th:nonce="${cspNonce}"}. A download keeps the stricter policy
 * its handler gave it.
 */
@Component
public class ContentSecurityPolicy implements HeaderWriter, HandlerInterceptor {

    /** Where the browsers send what the policy stopped. */
    public static final String REPORT_PATH = "/csp-report";

    /** The request attribute, and so the name a template reads it by. */
    private static final String NONCE = "cspNonce";
    private static final String ENFORCED = "Content-Security-Policy";
    private static final String REPORTED = "Content-Security-Policy-Report-Only";

    private final SecureRandom random = new SecureRandom();
    private final Mode mode;

    public ContentSecurityPolicy(CspProperties properties) {
        this.mode = properties.mode();
    }

    /** The nonce of the answer, made before the page is: the same for every script of it, and of no other answer. */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        nonceOf(request);
        return true;
    }

    /** Called as the answer is committed; one no handler answered has its nonce made here. */
    @Override
    public void writeHeaders(HttpServletRequest request, HttpServletResponse response) {
        if (mode == Mode.OFF || response.containsHeader(ENFORCED)) {
            return;
        }
        response.setHeader(mode == Mode.ENFORCE ? ENFORCED : REPORTED,
                policy(nonceOf(request), request.getContextPath()));
    }

    static String policy(String nonce, String contextPath) {
        return "default-src 'self'; "
                + "script-src 'self' 'nonce-" + nonce + "'; "
                + "style-src 'self' 'unsafe-inline'; "
                + "img-src 'self' data:; "
                + "object-src 'none'; "
                + "base-uri 'self'; "
                + "form-action 'self'; "
                + "frame-ancestors 'none'; "
                + "report-uri " + contextPath + REPORT_PATH;
    }

    private String nonceOf(HttpServletRequest request) {
        String nonce = (String) request.getAttribute(NONCE);
        if (nonce == null) {
            byte[] bytes = new byte[16];
            random.nextBytes(bytes);
            nonce = Base64.getEncoder().encodeToString(bytes);
            request.setAttribute(NONCE, nonce);
        }
        return nonce;
    }
}

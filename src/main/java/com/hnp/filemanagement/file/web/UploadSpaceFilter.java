package com.hnp.filemanagement.file.web;

import com.hnp.filemanagement.file.domain.UploadSpaceException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.unit.DataSize;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Locale;

/**
 * Room for the file a form brings ({@link UploadSpace}). Tomcat writes a form to disk as soon as anything asks for a
 * parameter, and the first to ask is the check of its CSRF token: this stands before that, in the chain of the pages
 * and in the API's.
 *
 * <p>Nobody signs in with a file, so a form with one from somebody who has not signed in - or no longer is - is not
 * written at all. The rest of a refused form is read and thrown away by the server, up to
 * {@code server.tomcat.max-swallow-size}: a browser that is cut off while it sends shows its own error and never the
 * answer.
 */
public class UploadSpaceFilter extends OncePerRequestFilter {

    /** Where a refused form is answered ({@link UploadSpaceRefusal}), below {@code /api} for the API. */
    static final String REFUSED = "/upload-refused";
    static final String REFUSAL = UploadSpaceException.class.getName();

    private final UploadSpace space;
    private final long maxRequestBytes;

    /** @param maxRequestSize the server's own limit for a form, above which it takes none; negative for no limit */
    public UploadSpaceFilter(UploadSpace space, DataSize maxRequestSize) {
        this.space = space;
        this.maxRequestBytes = maxRequestSize.toBytes();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String type = request.getContentType();
        return type == null || !type.toLowerCase(Locale.ROOT).startsWith("multipart/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!signedIn()) {
            if ("XMLHttpRequest".equals(request.getHeader("X-Requested-With"))) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            } else {
                response.sendRedirect(request.getContextPath() + "/login");
            }
            return;
        }
        long length = request.getContentLengthLong();
        if (maxRequestBytes >= 0 && length > maxRequestBytes) {
            // Refused by the server before it writes any of it, and answered as every file too large.
            chain.doFilter(request, response);
            return;
        }
        UploadSpace.Reservation reservation;
        try {
            // With no length it may be as long as a form may be.
            reservation = space.reserveForm(length >= 0 ? length : Math.max(0, maxRequestBytes));
        } catch (UploadSpaceException e) {
            request.setAttribute(REFUSAL, e);
            String api = request.getServletPath().startsWith("/api/") ? "/api" : "";
            request.getRequestDispatcher(api + REFUSED).forward(new WithoutBody(request), response);
            return;
        }
        try (reservation) {
            chain.doFilter(request, response);
        }
    }

    private static boolean signedIn() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
    }

    /** A request to be answered only: no form for anybody to parse, and nothing for the CSRF check to ask about. */
    private static final class WithoutBody extends HttpServletRequestWrapper {

        private WithoutBody(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getMethod() {
            return "GET";
        }

        @Override
        public String getContentType() {
            return null;
        }

        @Override
        public String getHeader(String name) {
            return HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name) ? null : super.getHeader(name);
        }
    }
}

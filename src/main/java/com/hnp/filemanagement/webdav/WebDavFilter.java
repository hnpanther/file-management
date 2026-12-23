package com.hnp.filemanagement.webdav;

import com.hnp.filemanagement.file.domain.UploadSpaceException;
import com.hnp.filemanagement.file.domain.FileLockedException;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.file.web.ContentDispositions;
import com.hnp.filemanagement.file.web.SpooledRequestBody;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import org.springframework.web.util.UriUtils;
import com.hnp.filemanagement.shared.validation.ValidationUtil;
import com.hnp.filemanagement.folder.domain.QuotaExceededException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RFC 4918 WebDAV HTTP dispatcher running inside {@code davSecurityFilterChain} right after Spring
 * Security's {@code AuthorizationFilter} (roadmap 13.19).
 *
 * <p>Running as a filter inside the dedicated {@code /dav/**} chain allows all RFC 4918 HTTP verbs
 * ({@code PROPFIND}, {@code PROPPATCH}, {@code MKCOL}, {@code COPY}, {@code MOVE}, {@code LOCK},
 * {@code UNLOCK}) to execute identically in embedded Tomcat and in {@code MockMvc} without hitting
 * {@code HttpServlet}'s standard-method-only 501 dispatch wall.
 */
public class WebDavFilter extends OncePerRequestFilter {

    private static final Logger logger = LoggerFactory.getLogger(WebDavFilter.class);
    private static final String ALLOWED_METHODS =
            "OPTIONS, GET, HEAD, PUT, DELETE, PROPFIND, PROPPATCH, MKCOL, COPY, MOVE, LOCK, UNLOCK";
    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);
    private static final Pattern TIMEOUT_SECOND = Pattern.compile("Second-(\\d+)", Pattern.CASE_INSENSITIVE);

    private final WebDavService webDavService;
    private final WebDavProperties properties;

    public WebDavFilter(WebDavService webDavService, WebDavProperties properties) {
        this.webDavService = webDavService;
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!properties.enabled()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        if (properties.requireHttps() && !isSecureRequest(request)) {
            logger.warn("Rejecting plain-HTTP WebDAV {} {} because filemanagement.webdav.require-https=true "
                    + "(use HTTPS in production, or set FILEMANAGEMENT_WEBDAV_REQUIRE_HTTPS=false for local HTTP testing)",
                    request.getMethod(), request.getRequestURI());
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("text/plain; charset=utf-8");
            response.getWriter().write("WebDAV requires HTTPS");
            return;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserDetailsImpl user)) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"file-management\", charset=\"UTF-8\"");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }

        String method = request.getMethod().toUpperCase(Locale.ROOT);
        try {
            List<String> segments = parseMountSegments(request.getRequestURI(), request.getContextPath());
            switch (method) {
                case "OPTIONS" -> handleOptions(response);
                case "PROPFIND" -> handlePropfind(request, response, segments, user);
                case "PROPPATCH" -> handleProppatch(response, segments, user);
                case "GET" -> handleGetOrHead(response, segments, true, user);
                case "HEAD" -> handleGetOrHead(response, segments, false, user);
                case "PUT" -> handlePut(request, response, segments, user);
                case "MKCOL" -> handleMkcol(response, segments, user);
                case "DELETE" -> handleDelete(response, segments, user);
                case "MOVE" -> handleMoveOrCopy(request, response, segments, true, user);
                case "COPY" -> handleMoveOrCopy(request, response, segments, false, user);
                case "LOCK" -> handleLock(request, response, segments, user);
                case "UNLOCK" -> handleUnlock(request, response, segments, user);
                default -> {
                    response.setHeader(HttpHeaders.ALLOW, ALLOWED_METHODS);
                    response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
                }
            }
        } catch (ResourceNotFoundException e) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        } catch (AccessDeniedException e) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        } catch (FileLockedException e) {
            response.setStatus(423); // RFC 4918 Locked
            writeXml(response, 423, WebDavXml.errorXml("lock-token-submitted"));
        } catch (WebDavService.PreconditionFailedException e) {
            response.setStatus(HttpServletResponse.SC_PRECONDITION_FAILED);
        } catch (QuotaExceededException e) {
            response.setStatus(507);
        } catch (WebDavScratchStore.ScratchQuotaExceeded | UploadSpaceException e) {
            logger.warn("DAV {} refused: {}", method, e.getMessage());
            response.setStatus(507);
        } catch (WebDavService.UploadTooLarge | MaxUploadSizeExceededException e) {
            response.setStatus(413);
        } catch (WebDavService.AlreadyMappedException e) {
            response.setHeader(HttpHeaders.ALLOW, ALLOWED_METHODS);
            response.setStatus(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
        } catch (WebDavService.MissingParentException | DataIntegrityViolationException e) {
            // The second is two requests making one name at the same moment; the index refuses the later.
            response.setStatus(HttpServletResponse.SC_CONFLICT);
        } catch (DuplicateResourceException | DependencyResourceException | BusinessException e) {
            response.setStatus(HttpServletResponse.SC_CONFLICT);
        } catch (InvalidDataException e) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
        } catch (IOException | RuntimeException e) {
            // Left to the container it becomes a dispatch to /error, which the browser chain answers with
            // a redirect to the login page - and a drive reads that as anything but a failure.
            if (response.isCommitted()) {
                throw e;
            }
            logger.error("DAV {} failed for user id={}", method, user.getId(), e);
            response.reset();
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        } finally {
            logger.debug("DAV {} {} by {} -> {}", method, request.getRequestURI(), user.getUsername(), response.getStatus());
        }
    }

    private void handleOptions(HttpServletResponse response) {
        response.setHeader(HttpHeaders.ALLOW, ALLOWED_METHODS);
        response.setHeader("Public", ALLOWED_METHODS);
        response.setHeader("DAV", "1, 2");
        response.setHeader("MS-Author-Via", "DAV");
        response.setContentLength(0);
        response.setStatus(HttpServletResponse.SC_OK);
    }

    private void handlePropfind(HttpServletRequest request, HttpServletResponse response,
                                List<String> segments, UserDetailsImpl user) throws IOException {
        String depthHeader = request.getHeader("Depth");
        int depth;
        if (depthHeader == null || depthHeader.isBlank() || "1".equals(depthHeader.trim())) {
            depth = 1;
        } else if ("0".equals(depthHeader.trim())) {
            depth = 0;
        } else if ("infinity".equalsIgnoreCase(depthHeader.trim())) {
            writeXml(response, HttpServletResponse.SC_FORBIDDEN, WebDavXml.errorXml("propfind-finite-depth"));
            return;
        } else {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        List<WebDavXml.ResourceProp> props = webDavService.propfind(segments, depth, user);
        writeXml(response, 207, WebDavXml.multiStatus(props));
    }

    private void handleProppatch(HttpServletResponse response, List<String> segments, UserDetailsImpl user) throws IOException {
        webDavService.checkPropertyTarget(segments, user);
        String href = WebDavXml.encodeHref(WebDavService.MOUNT, segments, false);
        writeXml(response, 207, WebDavXml.proppatchOk(href));
    }

    private void handleGetOrHead(HttpServletResponse response, List<String> segments,
                                 boolean sendBody, UserDetailsImpl user) throws IOException {
        WebDavService.DownloadResult res = webDavService.getOrHead(segments, sendBody, user);
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(res.contentType() != null ? res.contentType() : "application/octet-stream");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDispositions.of(false, res.fileName()));
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Content-Security-Policy", "default-src 'none'");
        response.setContentLengthLong(res.contentLength());
        if (res.etag() != null) {
            response.setHeader(HttpHeaders.ETAG, "\"" + res.etag() + "\"");
        }
        if (res.lastModified() != null) {
            response.setHeader(HttpHeaders.LAST_MODIFIED, RFC_1123.format(res.lastModified()));
        }
        if (!sendBody) {
            return;
        }
        try (InputStream in = res.body().getInputStream()) {
            in.transferTo(response.getOutputStream());
        }
    }

    private void handlePut(HttpServletRequest request, HttpServletResponse response,
                           List<String> segments, UserDetailsImpl user) throws IOException {
        webDavService.checkPut(segments, request.getContentLengthLong(), user);
        WebDavService.PutResult res;
        try (SpooledRequestBody body = webDavService.receive(segments, request.getInputStream(),
                request.getContentLengthLong(), request.getContentType())) {
            res = webDavService.put(segments, body, user);
        }
        if (res.etag() != null) {
            response.setHeader(HttpHeaders.ETAG, "\"" + res.etag() + "\"");
        }
        response.setStatus(res.statusCode());
    }

    private void handleMkcol(HttpServletResponse response, List<String> segments, UserDetailsImpl user) {
        webDavService.mkcol(segments, user);
        response.setStatus(HttpServletResponse.SC_CREATED);
    }

    private void handleDelete(HttpServletResponse response, List<String> segments, UserDetailsImpl user) {
        webDavService.delete(segments, user);
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    private void handleMoveOrCopy(HttpServletRequest request, HttpServletResponse response,
                                  List<String> sourceSegments, boolean isMove, UserDetailsImpl user) throws IOException {
        String destHeader = request.getHeader("Destination");
        if (destHeader == null || destHeader.isBlank()) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        String destPath = extractDestinationPath(destHeader, request);
        if (destPath == null) {
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }
        List<String> destSegments = parseMountSegments(destPath, request.getContextPath());
        String overwriteHeader = request.getHeader("Overwrite");
        boolean overwrite = overwriteHeader == null || !"F".equalsIgnoreCase(overwriteHeader.trim());

        int status = isMove
                ? webDavService.move(sourceSegments, destSegments, overwrite, user)
                : webDavService.copy(sourceSegments, destSegments, overwrite, user);
        response.setStatus(status);
    }

    private void handleLock(HttpServletRequest request, HttpServletResponse response,
                            List<String> segments, UserDetailsImpl user) throws IOException {
        Integer timeoutSeconds = parseTimeoutSeconds(request.getHeader("Timeout"));
        WebDavService.LockResult result = webDavService.lock(segments, timeoutSeconds, user);
        response.setHeader("Lock-Token", WebDavXml.formatLockTokenHeader(result.lock().token()));
        writeXml(response, HttpServletResponse.SC_OK, WebDavXml.lockResponse(result.lock()));
    }

    private void handleUnlock(HttpServletRequest request, HttpServletResponse response,
                              List<String> segments, UserDetailsImpl user) {
        webDavService.unlock(segments, request.getHeader("Lock-Token"), user);
        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
    }

    // ------------------------------------------------------------------ path & header helpers

    private static boolean isSecureRequest(HttpServletRequest request) {
        // Tomcat processes forwarded headers only from configured proxies.
        return request.isSecure();
    }

    static List<String> parseMountSegments(String rawUri, String contextPath) {
        String path = rawUri;
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        if (!path.equals(WebDavService.MOUNT) && !path.startsWith(WebDavService.MOUNT + "/")) {
            throw new InvalidDataException("outside DAV mount");
        }
        path = path.substring(WebDavService.MOUNT.length());
        List<String> segments = new ArrayList<>();
        for (String part : path.split("/")) {
            if (part.isEmpty()) {
                continue;
            }
            String decoded;
            try {
                decoded = UriUtils.decode(part, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                throw new InvalidDataException("invalid DAV path encoding");
            }
            if (".".equals(decoded) || "..".equals(decoded) || decoded.contains("/") || decoded.contains("\\")) {
                throw new InvalidDataException("unsafe WebDAV path segment");
            }
            if (!ValidationUtil.checkCorrectDirectoryName(decoded)) {
                throw new InvalidDataException("invalid DAV resource name");
            }
            segments.add(decoded);
        }
        return segments;
    }

    private static String extractDestinationPath(String header, HttpServletRequest request) {
        try {
            URI uri = URI.create(header.trim());
            if (uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getUserInfo() != null) return null;
            if (uri.isAbsolute()) {
                int port = uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
                if (!request.getScheme().equalsIgnoreCase(uri.getScheme())
                        || !request.getServerName().equalsIgnoreCase(uri.getHost()) || port != request.getServerPort()) {
                    return null;
                }
            } else if (uri.getRawAuthority() != null) {
                return null;
            }
            return uri.getRawPath();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Integer parseTimeoutSeconds(String header) {
        if (header == null || header.isBlank()) {
            return null;
        }
        Matcher m = TIMEOUT_SECOND.matcher(header);
        if (!m.find()) {
            return null;
        }
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void writeXml(HttpServletResponse response, int status, String xml) throws IOException {
        response.setStatus(status);
        response.setContentType(WebDavXml.XML_UTF8);
        response.getWriter().write(xml);
    }
}

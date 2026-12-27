package com.hnp.filemanagement.shared.web;

import com.hnp.filemanagement.shared.metadata.MetadataFormException;
import java.util.Map;
import com.hnp.filemanagement.file.domain.UploadSpaceException;
import com.hnp.filemanagement.archive.ArchiveInterruptedException;
import com.hnp.filemanagement.archive.TooManyArchivesException;
import com.hnp.filemanagement.file.domain.FileLockedException;
import com.hnp.filemanagement.retention.RetainedException;
import com.hnp.filemanagement.shared.exception.PublishNotAllowedException;
import com.hnp.filemanagement.shared.exception.BusinessException;
import com.hnp.filemanagement.shared.exception.DependencyResourceException;
import com.hnp.filemanagement.shared.exception.DuplicateResourceException;
import com.hnp.filemanagement.shared.exception.InvalidDataException;
import com.hnp.filemanagement.shared.exception.LocalizedRefusal;
import com.hnp.filemanagement.shared.exception.PreconditionFailedException;
import com.hnp.filemanagement.shared.exception.ResourceNotFoundException;
import com.hnp.filemanagement.shared.exception.StorageUnavailableException;
import com.hnp.filemanagement.identity.security.UserDetailsImpl;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.unit.DataSize;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.net.URI;

/**
 * The single exception handler for the whole application, HTML and REST alike.
 *
 * <p>There used to be a second advice scoped to {@code FileApi}. It duplicated this one and
 * disagreed with it - mapping {@code AccessDeniedException} to 400, for instance - so the same
 * failure answered differently depending on which endpoint you hit. One advice, one contract.
 *
 * <p>Two shapes come out of here, chosen by what the caller asked for:
 *
 * <ul>
 *   <li>a request that accepts {@code text/html} gets {@code error.html} with the right status;</li>
 *   <li>anything else gets an RFC 9457 {@link ProblemDetail} as {@code application/problem+json}.</li>
 * </ul>
 *
 * <p>The status comes from the {@link ResponseStatus} annotation on the exception itself, so the
 * exception stays the single source of truth: {@code ResourceNotFoundException} is 404,
 * {@code DuplicateResourceException} and {@code DependencyResourceException} are 409,
 * {@code InvalidDataException} is 400, {@code BusinessException} is 417 and
 * {@code StorageUnavailableException} 503 (with {@code Retry-After}, handled on its own).
 * Endpoints used to catch these and flatten them all to 400 with a hand-written sentence; they no
 * longer catch them at all.
 *
 * <p>Messages from domain exceptions carry ids and occasionally paths, so they are logged but never
 * returned for an unexpected failure - a 500 gets a generic, translated message.
 */
@ControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** RFC 9457 asks for a stable URI per problem kind; these are documentation anchors. */
    private static final String PROBLEM_BASE = "https://github.com/hnpanther/file-management/blob/main/docs/issues.md#";

    private final MessageSource messageSource;
    /** The server's upload cap, named in the answer to an upload above it. */
    private final DataSize uploadCap;

    public GlobalExceptionHandler(MessageSource messageSource,
                                  @Value("${spring.servlet.multipart.max-file-size:20MB}") DataSize uploadCap) {
        this.messageSource = messageSource;
        this.uploadCap = uploadCap;
    }

    // ------------------------------------------------------------------ domain failures

    @ExceptionHandler({ResourceNotFoundException.class, DuplicateResourceException.class,
            DependencyResourceException.class, BusinessException.class, InvalidDataException.class,
            PreconditionFailedException.class, FileLockedException.class, RetainedException.class,
            PublishNotAllowedException.class, TooManyArchivesException.class})
    public Object domainException(RuntimeException e, @AuthenticationPrincipal UserDetailsImpl principal,
                                  HttpServletRequest request) {

        HttpStatus status = statusOf(e);
        log(principal, request, e.getClass().getSimpleName() + ": " + e.getMessage(), status);

        // A domain message names what the caller got wrong, so it is safe and useful to return -
        // in the page's language when the exception carries a message code and a page asked.
        String detail;
        if (e instanceof LocalizedRefusal refusal && refusal.getMessageCode().isPresent() && !isMachineApi(request)) {
            detail = messageSource.getMessage(refusal.getMessageCode().get(), refusal.getMessageArguments(),
                    LocaleContextHolder.getLocale());
        } else {
            detail = e.getMessage();
        }
        Object answer = respond(request, status, detail, e.getClass().getSimpleName());
        if (e instanceof TooManyArchivesException && answer instanceof ResponseEntity<?> entity) {
            return ResponseEntity.status(entity.getStatusCode()).headers(entity.getHeaders())
                    .header(HttpHeaders.RETRY_AFTER, "30").body(entity.getBody());
        }
        if (e instanceof MetadataFormException refused && answer instanceof ResponseEntity<?> entity
                && entity.getBody() instanceof ProblemDetail problem) {
            // Field by field, for a client that shows its own form - never the values.
            problem.setProperty("fields", refused.defects().stream().map(defect -> Map.of("key", defect.key(),
                    "title", defect.title(), "problem", defect.problem().name(), "message", defect.english())).toList());
        }
        return answer;
    }

    /** Let through to the server, which cuts the connection: its bytes had begun to go ({@link ArchiveInterruptedException}). */
    @ExceptionHandler(ArchiveInterruptedException.class)
    public void archiveInterrupted(ArchiveInterruptedException e) {
        throw e;
    }

    /**
     * The storage behind the request failed - the object store does not answer, the disk is full
     * (2.7.1, issue 100). 503 with {@code Retry-After}: the request was fine and is worth sending
     * again. It was a {@code BusinessException}'s 417, which told a client it had asked wrongly and
     * should not retry. The store's own message names a key, so it is logged and not returned.
     */
    @ExceptionHandler(StorageUnavailableException.class)
    public Object storageUnavailable(StorageUnavailableException e, @AuthenticationPrincipal UserDetailsImpl principal,
                                     HttpServletRequest request, HttpServletResponse response) {

        logger.error("user=[{}] {} {} -> 503 storage unavailable: {}",
                principal == null ? "anonymous" : principal.getId() + "/" + principal.getUsername(),
                request.getMethod(), GlobalGeneralLogging.fullPath(request), e.getMessage());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(StorageUnavailableException.RETRY_AFTER_SECONDS));
        return respond(request, HttpStatus.SERVICE_UNAVAILABLE,
                detail(request, "error.storageUnavailable", "the file storage is not available; try again shortly"),
                "StorageUnavailable");
    }

    /** No temporary room for an upload now (roadmap 13.21): a 503 worth repeating, like a store that does not answer. */
    @ExceptionHandler(UploadSpaceException.class)
    public Object noUploadSpace(UploadSpaceException e, @AuthenticationPrincipal UserDetailsImpl principal,
                                HttpServletRequest request, HttpServletResponse response) {

        log(principal, request, "UploadSpaceException: " + e.getMessage(), HttpStatus.SERVICE_UNAVAILABLE);
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(UploadSpaceException.RETRY_AFTER_SECONDS));
        return respond(request, HttpStatus.SERVICE_UNAVAILABLE,
                detail(request, "error.uploadSpace", "the server has no temporary room for this upload now; try again in a minute"),
                "UploadSpace");
    }

    /**
     * A {@code @PreAuthorize} denial is raised inside the controller invocation, so it never reaches
     * Spring Security's {@code ExceptionTranslationFilter} and its accessDeniedPage. It is handled
     * here, and answers 403 - the retired API advice answered 400, which told a client nothing.
     */
    @ExceptionHandler(AccessDeniedException.class)
    public Object accessDenied(AccessDeniedException e, @AuthenticationPrincipal UserDetailsImpl principal,
                               HttpServletRequest request) {

        log(principal, request, "AccessDeniedException: " + e.getMessage(), HttpStatus.FORBIDDEN);
        return respond(request, HttpStatus.FORBIDDEN,
                detail(request, "error.accessDenied", "not authorised for this resource"), "AccessDenied");
    }

    /**
     * A body that Jackson cannot read is the caller's mistake, not a server fault. Without this it
     * fell through to {@link #uncaughtException} and answered 500 - which mattered once the
     * endpoints started binding request records instead of parsing the raw body themselves.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Object unreadableBody(HttpMessageNotReadableException e,
                                 @AuthenticationPrincipal UserDetailsImpl principal,
                                 HttpServletRequest request) {

        log(principal, request, "HttpMessageNotReadableException: " + e.getMessage(), HttpStatus.BAD_REQUEST);

        // The exception message quotes the offending payload, so it is not echoed back.
        return respond(request, HttpStatus.BAD_REQUEST,
                detail(request, "error.invalidRequestBody", "request body is not readable"), "InvalidRequestBody");
    }

    /**
     * A path variable or query parameter that will not convert - {@code /file-info/abc} where an
     * {@code int} is declared. That is the caller's mistake, so it is 400.
     *
     * <p>Without this it fell through to {@link #uncaughtException} and answered <b>500</b>, telling
     * an integration that the server had broken when in fact it had been sent nonsense. Oracle APEX
     * hit exactly this by declaring its ids as {@code varchar2}.
     *
     * <p>Only the parameter <em>name</em> is echoed. The offending value came from the caller and
     * may be anything at all, so it is logged and not reflected.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public Object typeMismatch(MethodArgumentTypeMismatchException e,
                               @AuthenticationPrincipal UserDetailsImpl principal,
                               HttpServletRequest request) {

        log(principal, request, "MethodArgumentTypeMismatchException: " + e.getMessage(),
                HttpStatus.BAD_REQUEST);

        // A v1 id segment (ExternalId) takes the external id only since 2.4.0; a client still
        // sending the number is told so, without the value being echoed.
        String english = e.getRequiredType() == ExternalId.class
                ? "invalid value for parameter '" + e.getName() + "': it takes the external id (a UUID), not the numeric id"
                : "invalid value for parameter '" + e.getName() + "'";
        return respond(request, HttpStatus.BAD_REQUEST,
                detail(request, "error.invalidParameter", english),
                "InvalidParameter");
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public Object methodNotSupported(HttpRequestMethodNotSupportedException e,
                                     @AuthenticationPrincipal UserDetailsImpl principal,
                                     HttpServletRequest request) {

        log(principal, request, "HttpRequestMethodNotSupportedException: " + e.getMessage(),
                HttpStatus.METHOD_NOT_ALLOWED);
        return respond(request, HttpStatus.METHOD_NOT_ALLOWED, e.getMessage(), "MethodNotSupported");
    }

    /**
     * A missing resource must answer 404. Returning the HTML error page with a 200, as this once
     * did, makes a failed script tag arrive as a valid HTML document: the browser then reports
     * "Uncaught SyntaxError: Unexpected token '&lt;'" and the real cause is invisible.
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public Object noResourceFound(NoResourceFoundException e, @AuthenticationPrincipal UserDetailsImpl principal,
                                  HttpServletRequest request) {

        // Expected often enough (a probe for /robots.txt) that ERROR would be noise.
        log(principal, request, "NoResourceFoundException: " + e.getMessage(), HttpStatus.NOT_FOUND);

        if (!wantsHtml(request)) {
            return ResponseEntity.notFound().build();
        }
        return htmlError(HttpStatus.NOT_FOUND, message("error.notFound"));
    }

    /**
     * An upload above the server's cap ({@code spring.servlet.multipart.max-file-size}): a form
     * part Tomcat refused to parse - which happens before any handler runs, so only an advice can
     * answer it - or a v2 body cut off while it was spooled. 413 with the cap in the sentence; it
     * used to fall through to {@link #uncaughtException} and answer 500.
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Object uploadTooLarge(MaxUploadSizeExceededException e, @AuthenticationPrincipal UserDetailsImpl principal,
                                 HttpServletRequest request) {

        log(principal, request, "MaxUploadSizeExceededException: " + e.getMessage(), HttpStatus.CONTENT_TOO_LARGE);

        String cap = readable(e.getMaxUploadSize() > 0 ? e.getMaxUploadSize() : uploadCap.toBytes());
        String detail = isMachineApi(request)
                ? "the upload is larger than the server's cap of " + cap
                : messageSource.getMessage("error.uploadTooLarge", new Object[]{cap}, LocaleContextHolder.getLocale());
        return respond(request, HttpStatus.CONTENT_TOO_LARGE, detail, "UploadTooLarge");
    }

    /**
     * The client hung up while the bytes were going out. Not an error on this side, and not one
     * that can be answered: the response is already committed.
     *
     * <p>A PDF preview does this every time - Chrome's viewer drops the first request as soon as
     * it has the header and re-requests with {@code Range} - and it used to produce two stack
     * traces per preview: this exception logged at ERROR as "unhandled", and then an
     * {@code IllegalStateException} from trying to render the HTML error page onto a stream that
     * had already been written to. Spring wraps Tomcat's {@code ClientAbortException} in this type
     * before it reaches an advice, so this is the one to catch.
     */
    @ExceptionHandler(AsyncRequestNotUsableException.class)
    public void clientWentAway(AsyncRequestNotUsableException e, HttpServletRequest request) {
        logger.debug("client closed the connection during {} {}: {}", request.getMethod(),
                GlobalGeneralLogging.fullPath(request), e.getMessage());
    }

    /**
     * Anything unforeseen is a 500 with a generic message. This used to return 200 with the HTML
     * error page, so a failing JSON endpoint looked successful to its caller.
     */
    @ExceptionHandler(Exception.class)
    public Object uncaughtException(Exception e, @AuthenticationPrincipal UserDetailsImpl principal,
                                    HttpServletRequest request) {

        logger.error("unhandled exception on {} {}", request.getMethod(),
                GlobalGeneralLogging.fullPath(request), e);

        // Never echo an unexpected exception message: it can carry SQL, paths or ids.
        return respond(request, HttpStatus.INTERNAL_SERVER_ERROR,
                detail(request, "error.unexpected", "unexpected server error"), "Unexpected");
    }

    // ------------------------------------------------------------------ shaping

    /** HTML for a browser navigation, RFC 9457 for everything else. */
    private Object respond(HttpServletRequest request, HttpStatus status, String detail, String kind) {
        if (wantsHtml(request)) {
            return htmlError(status, detail);
        }
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create(PROBLEM_BASE + kind.toLowerCase()));
        problem.setTitle(kind);
        problem.setProperty("path", GlobalGeneralLogging.fullPath(request));
        return ResponseEntity.status(status).body(problem);
    }

    private ModelAndView htmlError(HttpStatus status, String message) {
        ModelAndView modelAndView = new ModelAndView();
        modelAndView.addObject("message", message);
        modelAndView.setViewName("error.html");
        modelAndView.setStatus(status);
        return modelAndView;
    }

    /**
     * The status declared on the exception type. Reading the annotation keeps the mapping in one
     * place - on the exception - instead of repeating it here and drifting.
     */
    private static HttpStatus statusOf(RuntimeException e) {
        ResponseStatus annotation = e.getClass().getAnnotation(ResponseStatus.class);
        return annotation == null ? HttpStatus.BAD_REQUEST : HttpStatus.valueOf(annotation.code().value());
    }

    private static boolean wantsHtml(HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("text/html");
    }

    private void log(UserDetailsImpl principal, HttpServletRequest request, String what, HttpStatus status) {
        String who = principal == null
                ? "anonymous"
                : principal.getId() + "/" + principal.getUsername();
        logger.warn("user=[{}] {} {} -> {} {}", who, request.getMethod(),
                GlobalGeneralLogging.fullPath(request), status.value(), what);
    }

    /**
     * The wording for a generic failure, chosen by who is asking.
     *
     * <p>{@code /api/**} is the machine-facing surface and its callers are programs, so it gets the
     * English text; everything else is the Persian UI and gets the translated one. Both halves used
     * to receive the Persian string, so an integration reading a 500 got a sentence in a script it
     * could not act on - and {@code FileApi}'s own documentation claimed otherwise.
     *
     * <p>This only applies to messages this class composes. A domain exception's own message is
     * already English and is passed through untouched.
     */
    private String detail(HttpServletRequest request, String messageCode, String machineText) {
        return isMachineApi(request) ? machineText : message(messageCode);
    }

    /** True for the versioned REST surface. The context path is stripped so a deployment under a
     * prefix still answers the same way. */
    private static boolean isMachineApi(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return path.startsWith("/api/");
    }

    /** {@code 1 GB}, {@code 20 MB}, {@code 4 KB} - the largest whole unit, as a cap is set. */
    static String readable(long bytes) {
        long kb = 1024L;
        long mb = kb * 1024L;
        long gb = mb * 1024L;
        if (bytes >= gb && bytes % gb == 0) {
            return bytes / gb + " GB";
        }
        if (bytes >= mb) {
            return bytes / mb + " MB";
        }
        return Math.max(bytes / kb, 1) + " KB";
    }

    private String message(String code) {
        return messageSource.getMessage(code, null, LocaleContextHolder.getLocale());
    }
}

package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.identity.domain.ApiKey;
import com.hnp.filemanagement.identity.domain.PermissionEnum;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import com.hnp.filemanagement.identity.signin.SignInAudit;
import com.hnp.filemanagement.identity.signin.SignInEvent;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Turns {@code Authorization: Bearer fmk_…} into an authenticated request (roadmap 9.2).
 *
 * <p><b>It never rejects anything.</b> A missing, malformed or refused credential simply leaves the
 * security context empty and the request carries on to the chain's own entry point, which answers
 * 401 with the {@code WWW-Authenticate} header already agreed there. A filter that wrote its own
 * error response would be a second place that decides what an unauthenticated API request looks
 * like, and the two would drift.
 *
 * <p><b>A password is never looked at</b> (issue 130): the API takes a key and nothing else. One
 * presented (HTTP Basic) is recorded with the refused sign-ins, by its user name, so that an operator
 * sees which integration has not been given a key. An account named in {@link ApiPasswordAccounts} is left to the filter
 * after this one.
 *
 * <p>The principal is a {@link UserDetailsImpl} whose {@code id} is the person who created the key.
 * That is what keeps the audit trail whole — {@code action_history.created_by} is a foreign key to
 * {@code user}, and every service in this application takes a {@code principalId} — while
 * {@code apiKeyId} marks the request as a key's rather than a person's, so folder access resolves
 * from the key's own scopes and not from the creator's.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private static final String SCHEME = "Bearer ";
    private static final String BASIC_SCHEME = "Basic ";

    private final ApiKeyService apiKeyService;
    private final SignInAudit signInAudit;

    private final ApiPasswordAccounts passwordAccounts;

    public ApiKeyAuthenticationFilter(ApiKeyService apiKeyService) {
        this(apiKeyService, null, null);
    }

    public ApiKeyAuthenticationFilter(ApiKeyService apiKeyService, SignInAudit signInAudit, ApiPasswordAccounts passwordAccounts) {
        this.apiKeyService = apiKeyService;
        this.signInAudit = signInAudit;
        this.passwordAccounts = passwordAccounts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            Optional<String> presented = presentedCredential(request);
            if (presented.isPresent()) {
                ApiKeyService.KeyAuthResult result = apiKeyService.authenticateDetailed(presented.get());
                if (result.apiKey().isPresent()) {
                    SecurityContextHolder.getContext().setAuthentication(authenticationFor(result.apiKey().get()));
                } else if (signInAudit != null) {
                    signInAudit.keyRefused(request, SignInEvent.Channel.KEY, result.keyId(), reasonOf(result.refusal()));
                }
            } else if (signInAudit != null && presentsPassword(request)
                    && (passwordAccounts == null || !passwordAccounts.holds(usernameOf(request)))) {
                signInAudit.passwordNotTaken(request, usernameOf(request));
            }
        }

        filterChain.doFilter(request, response);
    }

    private static SignInEvent.Reason reasonOf(ApiKeyService.KeyRefusalReason refusal) {
        if (refusal == null) {
            return SignInEvent.Reason.OTHER;
        }
        return switch (refusal) {
            case MALFORMED -> SignInEvent.Reason.MALFORMED;
            case UNKNOWN_KEY -> SignInEvent.Reason.UNKNOWN_KEY;
            case BAD_CREDENTIALS -> SignInEvent.Reason.BAD_CREDENTIALS;
            case REVOKED -> SignInEvent.Reason.REVOKED;
            case DISABLED -> SignInEvent.Reason.DISABLED;
            case EXPIRED -> SignInEvent.Reason.EXPIRED;
            case UNAVAILABLE -> SignInEvent.Reason.UNAVAILABLE;
        };
    }

    private static boolean presentsPassword(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        return header != null && header.regionMatches(true, 0, BASIC_SCHEME, 0, BASIC_SCHEME.length());
    }

    /** The name in front of the colon, and never what follows it; null when the header holds no name. */
    private static String usernameOf(HttpServletRequest request) {
        String encoded = request.getHeader(HttpHeaders.AUTHORIZATION).substring(BASIC_SCHEME.length()).trim();
        try {
            String decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            return colon <= 0 ? null : decoded.substring(0, colon);
        } catch (IllegalArgumentException notBase64) {
            return null;
        }
    }

    private static Optional<String> presentedCredential(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(SCHEME)) {
            return Optional.empty();
        }
        String value = header.substring(SCHEME.length()).trim();
        return value.isEmpty() ? Optional.empty() : Optional.of(value);
    }

    /**
     * The authorities a key holds, which are its own and not its creator's.
     *
     * <p>{@code API_KEY} is what the v2 endpoints will require. {@code API_HEALTH_TEST} is granted
     * as well so that a newly created key can be proved to work — that endpoint returns a fixed
     * string and its own comment describes it as a probe "that also proves the caller's token and
     * permission still work", which is exactly what somebody setting up an integration needs on day
     * one. The three v1 file operations are granted too, since 1.2.0 - see the note at the list - and
     * the three metadata ones, since 2.13.0, and the search in contents, since 2.15.0. Giving people access is
     * granted only to a key that was switched on for it (roadmap 13.25), and so is publishing (issue 152).
     * The rest of the v1 set is not: nothing else there is a file operation.
     */
    private static Authentication authenticationFor(ApiKey apiKey) {
        UserDetailsImpl principal = new UserDetailsImpl();
        principal.setId(apiKey.getCreatedBy().getId());
        principal.setUsername(apiKey.getKeyId());
        principal.setPassword("");
        principal.setEnabled(1);
        principal.setState(0);
        principal.setLoginType(0);
        principal.setApiKeyId(apiKey.getId());
        // The three v1 file operations as well: since the v1 delete checks folder access (issue
        // 78) and a key's scope applies whatever the enforcement flag says, a key on v1 reaches
        // exactly what it reaches on v2 - its own grants - and an integration may use whichever
        // shape suits it: v2 keys, or v1 ids (folderId, fileDetailsId).
        // And the metadata operations of 2.13.0 - reading, setting and searching metadata are file and
        // folder operations under the same grants - and the search in contents of 2.15.0, a read of
        // what the key could download, kept to its folders in the query as a download is.
        List<PermissionEnum> held = new ArrayList<>(List.of(PermissionEnum.API_KEY, PermissionEnum.API_HEALTH_TEST,
                PermissionEnum.API_SAVE_NEW_FILE, PermissionEnum.API_DELETE_FILE_DETAILS, PermissionEnum.API_DOWNLOAD_FILE,
                PermissionEnum.API_GET_METADATA, PermissionEnum.API_SET_METADATA, PermissionEnum.API_SEARCH_METADATA,
                PermissionEnum.API_SEARCH_FILE_CONTENTS));
        // Opening what it may write to to other people is a switch of the key's own, off unless asked for (roadmap 13.25).
        if (apiKey.isMayGiveAccess()) {
            held.add(PermissionEnum.API_GET_ACCESS);
            held.add(PermissionEnum.API_GIVE_ACCESS);
        }
        // As is making what it uploads public (issue 152).
        if (apiKey.isMayPublish()) {
            held.add(PermissionEnum.API_PUBLISH_FILE);
        }
        principal.setPermissions(held);

        return UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities());
    }
}

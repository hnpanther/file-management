package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.identity.domain.PasswordPolicyService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Redirects any signed-in browser user whose account carries {@code mustChangePassword == true}
 * to the self-service password-change page before they can access the rest of the application
 * (roadmap 13.14).
 *
 * <p>Active Directory-only accounts ({@code loginType == 2}) and API keys ({@code apiKeyId != null})
 * are never intercepted here. Static assets, login/logout, and the password-change page itself
 * remain reachable so the user can complete the change or sign out.
 */
public class ForcePasswordChangeFilter extends OncePerRequestFilter {

    public static final String CHANGE_PASSWORD_PATH = "/account/change-password";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof UserDetailsImpl principal
                && principal.getApiKeyId() == null
                && principal.getLoginType() != PasswordPolicyService.LOGIN_TYPE_AD_ONLY
                && principal.isMustChangePassword()) {

            String path = request.getRequestURI();
            String contextPath = request.getContextPath();
            String relative = contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)
                    ? path.substring(contextPath.length()) : path;

            if (!isAllowedPath(relative)) {
                if (relative.equals("/dav") || relative.startsWith("/dav/") || relative.startsWith("/api/") || isScriptCall(request)) {
                    response.setStatus(HttpStatus.FORBIDDEN.value());
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"title\":\"Password Change Required\",\"status\":403,"
                            + "\"detail\":\"You must change your password before continuing.\"}");
                    return;
                }
                response.sendRedirect(request.getContextPath() + CHANGE_PASSWORD_PATH + "?forced");
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    private static boolean isAllowedPath(String path) {
        return path.equals(CHANGE_PASSWORD_PATH)
                || path.equals("/logout")
                || path.equals("/login")
                || path.equals("/favicon.ico")
                || path.startsWith("/css/")
                || path.startsWith("/js/")
                || path.startsWith("/vendor/");
    }

    private static boolean isScriptCall(HttpServletRequest request) {
        if ("XMLHttpRequest".equals(request.getHeader("X-Requested-With"))) {
            return true;
        }
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("application/json") && !accept.contains("text/html");
    }
}

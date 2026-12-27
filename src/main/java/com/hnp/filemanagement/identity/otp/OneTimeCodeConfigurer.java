package com.hnp.filemanagement.identity.otp;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AbstractAuthenticationProcessingFilter;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * Puts the code's own step into the browser's chain: {@code POST /login/code}, answered as the form's
 * {@code POST /login} is - a session of a new id, registered, the sign-in recorded, the page that was asked for - since
 * it is given the very same session strategy, context repository and success handler.
 */
public class OneTimeCodeConfigurer extends AbstractHttpConfigurer<OneTimeCodeConfigurer, HttpSecurity> {

    public static final String PAGE = "/login/code";

    private final OtpSignIn otpSignIn;
    private final AuthenticationSuccessHandler signedIn;

    public OneTimeCodeConfigurer(OtpSignIn otpSignIn, AuthenticationSuccessHandler signedIn) {
        this.otpSignIn = otpSignIn;
        this.signedIn = signedIn;
    }

    @Override
    public void configure(HttpSecurity http) {
        CodeFilter filter = new CodeFilter(otpSignIn);
        filter.setAuthenticationSuccessHandler(signedIn);
        filter.setAuthenticationFailureHandler((request, response, exception) ->
                response.sendRedirect(request.getContextPath() + afterRefusal(exception)));
        filter.setSessionAuthenticationStrategy(http.getSharedObject(SessionAuthenticationStrategy.class));
        filter.setSecurityContextRepository(http.getSharedObject(SecurityContextRepository.class));
        http.addFilterAfter(filter, UsernamePasswordAuthenticationFilter.class);
    }

    private static String afterRefusal(AuthenticationException refusal) {
        if (refusal instanceof OneTimeCodeException code) {
            return switch (code.why()) {
                case WRONG -> PAGE + "?wrong";
                case GONE -> PAGE + "?gone";
                case START_AGAIN -> "/login?codeAgain";
            };
        }
        return refusal instanceof LockedException ? "/login?locked" : "/login?error";
    }

    private static final class CodeFilter extends AbstractAuthenticationProcessingFilter {

        private final OtpSignIn otpSignIn;

        CodeFilter(OtpSignIn otpSignIn) {
            super(PathPatternRequestMatcher.pathPattern(HttpMethod.POST, PAGE));
            this.otpSignIn = otpSignIn;
        }

        /** No manager: the code is checked against what was sent, and the account it was sent for is read again. */
        @Override
        public void afterPropertiesSet() {
            // nothing it needs is missing
        }

        @Override
        public Authentication attemptAuthentication(HttpServletRequest request, HttpServletResponse response) {
            return otpSignIn.complete(request, request.getParameter("code"));
        }
    }
}

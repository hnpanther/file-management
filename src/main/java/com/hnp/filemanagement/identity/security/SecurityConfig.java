package com.hnp.filemanagement.identity.security;

import com.hnp.filemanagement.identity.otp.OneTimeCodeConfigurer;
import com.hnp.filemanagement.identity.otp.OneTimeCodeRequiredException;
import com.hnp.filemanagement.identity.otp.OtpSettingService;
import com.hnp.filemanagement.identity.otp.OtpSignIn;
import com.hnp.filemanagement.file.web.UploadSpace;
import com.hnp.filemanagement.file.web.UploadSpaceFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.util.unit.DataSize;
import com.hnp.filemanagement.shared.config.FileManagementProperties;
import com.hnp.filemanagement.shared.web.csp.ContentSecurityPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.builders.AuthenticationManagerBuilder;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import com.hnp.filemanagement.identity.domain.ApiKeyService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import java.util.List;
import java.util.Map;
import org.springframework.security.web.authentication.ExceptionMappingAuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import com.hnp.filemanagement.identity.signin.SignInAudit;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.session.SessionInformationExpiredEvent;
import java.io.IOException;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity(securedEnabled = true, prePostEnabled = true)
public class SecurityConfig {

    /** Sent with every 401 of the network drive ({@code /dav}), whose clients sign in with a password. */
    private static final String BASIC_CHALLENGE = "Basic realm=\"file-management\", charset=\"UTF-8\"";

    /**
     * Sent with every 401 of {@code /api/**}, which takes an API key and nothing else (issue 130). One
     * scheme, never two in one header: the clients are programs that parse a challenge badly.
     */
    private static final String KEY_CHALLENGE = "Bearer realm=\"file-management\"";

    private final boolean activeDirectoryEnabled;

    private final DataSize maxRequestSize;

    private final BCryptPasswordEncoder passwordEncoder;

    private final UserDetailsService userDetailsService;

    private final ActiveDirectoryCustomAuthenticationProvider activeDirectoryCustomAuthenticationProvider;

    public SecurityConfig(BCryptPasswordEncoder passwordEncoder, UserDetailsService userDetailsService,
                          ActiveDirectoryCustomAuthenticationProvider activeDirectoryCustomAuthenticationProvider,
                          FileManagementProperties properties,
                          @Value("${spring.servlet.multipart.max-request-size:21MB}") DataSize maxRequestSize) {
        this.maxRequestSize = maxRequestSize;
        this.passwordEncoder = passwordEncoder;
        this.userDetailsService = userDetailsService;
        this.activeDirectoryCustomAuthenticationProvider = activeDirectoryCustomAuthenticationProvider;
        this.activeDirectoryEnabled = properties.auth().ldap().activedirectory().enabled();
    }

    @Bean
    public DaoAuthenticationProvider daoAuthenticationProvider() {
        // Spring Security 7 removed the no-arg constructor and the setUserDetailsService setter:
        // the UserDetailsService is now mandatory and supplied at construction.
        DaoAuthenticationProvider daoAuthenticationProvider = new DaoAuthenticationProvider(userDetailsService);
        daoAuthenticationProvider.setPasswordEncoder(passwordEncoder);
        return daoAuthenticationProvider;
    }

    /**
     * The providers, with {@link LoginAttempts} around them (2.7.4, issue 105): both chains use
     * this one manager, so the sign-in form and the API's HTTP Basic share one count of failures.
     */
    @Bean
    public AuthenticationManager authenticationManager(HttpSecurity httpSecurity, LoginAttempts loginAttempts,
                                                       SignInAudit signInAudit, OtpSettingService otpSettings) throws Exception {
        AuthenticationManagerBuilder authenticationManagerBuilder = httpSecurity.getSharedObject(AuthenticationManagerBuilder.class);

        if(activeDirectoryEnabled) {
            authenticationManagerBuilder.authenticationProvider(activeDirectoryCustomAuthenticationProvider)
                    .authenticationProvider(daoAuthenticationProvider());
        } else {
            authenticationManagerBuilder.authenticationProvider(daoAuthenticationProvider());
        }

        return new LockoutAuthenticationManager(authenticationManagerBuilder.build(), loginAttempts, signInAudit,
                otpSettings::asks);
    }

    /**
     * The browser chain: form login, sessions and CSRF, for everything the other two chains do not
     * claim. What is open without signing in is listed here and nowhere else.
     */
    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity httpSecurity, AuthenticationManager authenticationManager,
                                                   PublicFilesAuthorizationManager publicFilesAccess,
                                                   SessionRegistry sessionRegistry, SignInAudit signInAudit,
                                                   OtpSignIn otpSignIn, ContentSecurityPolicy contentSecurityPolicy,
                                                   UploadSpace uploadSpace) throws Exception {
        return httpSecurity
                .authorizeHttpRequests(
                        auth -> {
                            // Open to everyone, or to signed-in people only: the administrator's
                            // choice on /settings/general, asked on every request so that it
                            // takes effect without a restart.
                            auth.requestMatchers("/files/public-files/**", "/files/public-download/**")
                                    .access(publicFilesAccess);
                            auth.requestMatchers("/").permitAll();
                            // The login page and its status query flags (?error, ?locked, ?expired, ?logout):
                            // calling .failureHandler(...) clears FormLoginConfigurer's failureUrl, so
                            // formLogin().permitAll() would otherwise only permit exact "/login" with no query
                            // string and bounce "/login?error" back to "/login", hiding every sign-in message.
                            auth.requestMatchers("/login").permitAll();
                            // Between the password and the one-time code nobody is signed in (roadmap 13.23).
                            auth.requestMatchers(OneTimeCodeConfigurer.PAGE, OneTimeCodeConfigurer.PAGE + "/resend").permitAll();
                            // A temporary share link is the access (roadmap 10.5): public,
                            // whatever the public-files switch says; the token decides.
                            auth.requestMatchers("/share/**").permitAll();
                            auth.requestMatchers("/favicon.ico").permitAll();
                            auth.requestMatchers("/css/**").permitAll();
                            auth.requestMatchers("/js/**").permitAll();
                            // vendored third-party assets - stylesheets, scripts and the icon font
                            auth.requestMatchers("/vendor/**").permitAll();

                            // The OpenAPI document and the Swagger page (roadmap 9.6). Behind a
                            // permission rather than public, and on this chain rather than the
                            // machine one, so an anonymous visitor is sent to the login page
                            // instead of being answered with a Basic challenge a browser would
                            // turn into a native password box.
                            auth.requestMatchers("/api-docs", "/api-docs/**",
                                            "/swagger-ui.html", "/swagger-ui/**")
                                    .hasAnyAuthority("VIEW_API_DOCS", "ADMIN");

                            auth.anyRequest().authenticated();
                        }
                )
                .formLogin(form -> form
                        .loginPage("/login")
                        // "/" decides where a signed-in user actually belongs; see HomeController.
                        // Not alwaysUse, so a saved request still wins over the default target - and the
                        // sign-in recorded first (2.17.1).
                        .successHandler(signedIn(signInAudit))
                        // A locked name says so (issue 105); every other failure is the same "wrong
                        // username or password", whether or not the name exists.
                        .failureHandler(loginFailureHandler(otpSignIn))
                        .permitAll())
                // The code of a person who is asked for one, ending as the form does.
                .with(new OneTimeCodeConfigurer(otpSignIn, signedIn(signInAudit)), code -> { })
                .logout(
                        logout -> logout
                                // By a form alone: a link or a picture of another site signs nobody out (issue 161).
                                .logoutRequestMatcher(PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/logout"))
                                .logoutSuccessUrl("/login?logout")
                                // Recorded before the session goes (2.17.1).
                                .addLogoutHandler((request, response, authentication) ->
                                        signInAudit.signedOut(request, authentication))
                                .invalidateHttpSession(true)
                                .clearAuthentication(true)
                                .deleteCookies("JSESSIONID")
                                .permitAll()
                )
                // Signing out of a session that has ended already is no error: there is no token to send with it.
                .csrf(csrf -> csrf.ignoringRequestMatchers(request -> request.getSession(false) == null
                        && PathPatternRequestMatcher.pathPattern(HttpMethod.POST, "/logout").matches(request)))
                // Registered, not limited: -1 is "as many as you like", and registering is what
                // lets a disabled account's sessions be expired, and one ended from the page of who is
                // signed in (ActiveUserSessions). Its next request is sent to sign in again, saying why.
                .sessionManagement(session -> session.maximumSessions(-1).sessionRegistry(sessionRegistry)
                        .expiredSessionStrategy(SecurityConfig::sessionEnded))
                .requestCache(cache -> cache.requestCache(pageOnlyRequestCache()))
                // No full URL in the Referer of a request that leaves the site (2.7.4): a share
                // link's token is in its path. Spring Security sends the other protective headers
                // by itself (X-Frame-Options, nosniff, Cache-Control; HSTS over https).
                .headers(headers -> headers.referrerPolicy(referrer ->
                                referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.SAME_ORIGIN))
                        // Which scripts a page may run (roadmap 13.24).
                        .addHeaderWriter(contentSecurityPolicy))
                .exceptionHandling(ex -> ex
                        .accessDeniedPage("/access-denied")
                        // Two entry points, chosen by what made the request (issue 77). A script
                        // calling a resource endpoint after the session ended gets a 401 it can
                        // read; a person navigating gets the login page as before. Registered in
                        // this order on purpose: the first mapping is also the fallback, and the
                        // second matches everything, so form login's own registration is never
                        // consulted - but the redirect it would have sent is exactly this one.
                        .defaultAuthenticationEntryPointFor(
                                new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), SecurityConfig::isScriptCall)
                        .defaultAuthenticationEntryPointFor(
                                new LoginUrlAuthenticationEntryPoint("/login"), AnyRequestMatcher.INSTANCE))
                .authenticationManager(authenticationManager)
                .addFilterAfter(new ForcePasswordChangeFilter(), AnonymousAuthenticationFilter.class)
                // Before the CSRF check, which reads a parameter - and with it the server writes the whole form.
                .addFilterBefore(new UploadSpaceFilter(uploadSpace, maxRequestSize), CsrfFilter.class)
                .build();
    }

    /**
     * A request made by a page's script rather than by a person navigating: jQuery sets
     * {@code X-Requested-With} on every {@code $.ajax} call and the {@code fetch} calls in the
     * templates set it by hand; a request that asks for JSON and not for HTML is one as well.
     *
     * <p>One predicate, two uses: such a request is never remembered for after login (it would
     * dump the person on raw JSON), and it is answered {@code 401} rather than redirected when the
     * session has ended (a redirect would hand the script the login page with a {@code 200}).
     */
    /**
     * What a sign-in on the form does when it succeeds: recorded (2.17.1), then where it always went - the request
     * it was asked for if one was saved ({@link #pageOnlyRequestCache}), else {@code /}.
     */
    private AuthenticationSuccessHandler signedIn(SignInAudit signInAudit) {
        SavedRequestAwareAuthenticationSuccessHandler next = new SavedRequestAwareAuthenticationSuccessHandler();
        next.setDefaultTargetUrl("/");
        next.setRequestCache(pageOnlyRequestCache());
        return (request, response, authentication) -> {
            signInAudit.signedIn(request, authentication);
            next.onAuthenticationSuccess(request, response, authentication);
        };
    }

    private static AuthenticationFailureHandler loginFailureHandler(OtpSignIn otpSignIn) {
        ExceptionMappingAuthenticationFailureHandler handler = new ExceptionMappingAuthenticationFailureHandler();
        handler.setExceptionMappings(Map.of(LockedException.class.getName(), "/login?locked"));
        handler.setDefaultFailureUrl("/login?error");
        return (request, response, exception) -> {
            // The password was right, and a one-time code follows it (roadmap 13.23).
            if (exception instanceof OneTimeCodeRequiredException required) {
                response.sendRedirect(request.getContextPath() + switch (otpSignIn.begin(request, required)) {
                    case SENT -> OneTimeCodeConfigurer.PAGE;
                    case ALREADY_SENT -> OneTimeCodeConfigurer.PAGE + "?already";
                    case NOT_SENT -> "/login?codeNotSent";
                    case TOO_MANY -> "/login?codeTooMany";
                    case START_AGAIN -> "/login?codeAgain";
                });
                return;
            }
            handler.onAuthenticationFailure(request, response, exception);
        };
    }

    /**
     * What the next request of an ended session gets - the session itself already signed out by then
     * ({@code ConcurrentSessionFilter}): a page, the login page with a word on why; a script, a 401 it
     * can read, as when a session times out. Spring's own answer was a line of English text.
     */
    private static void sessionEnded(SessionInformationExpiredEvent event) throws IOException {
        HttpServletRequest request = event.getRequest();
        HttpServletResponse response = event.getResponse();
        if (isScriptCall(request)) {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
        } else {
            response.sendRedirect(request.getContextPath() + "/login?expired");
        }
    }

    private static boolean isScriptCall(HttpServletRequest request) {
        if ("XMLHttpRequest".equals(request.getHeader("X-Requested-With"))) {
            return true;
        }
        String accept = request.getHeader("Accept");
        return accept != null && accept.contains("application/json") && !accept.contains("text/html");
    }

    /**
     * Spring Security replays whatever request triggered the login prompt. Left unfiltered that can
     * be an AJAX call, a stylesheet or a JSON endpoint, and the user lands on raw JSON or a 404
     * after signing in. Only remember real page navigations; everything else falls through to the
     * form-login default target ("/").
     */
    private RequestCache pageOnlyRequestCache() {
        RequestMatcher pageNavigation = new AndRequestMatcher(
                PathPatternRequestMatcher.pathPattern(HttpMethod.GET, "/**"),
                new NegatedRequestMatcher(new OrRequestMatcher(
                        PathPatternRequestMatcher.pathPattern("/api/**"),
                        PathPatternRequestMatcher.pathPattern("/resource/**"),
                        PathPatternRequestMatcher.pathPattern("/vendor/**"),
                        PathPatternRequestMatcher.pathPattern("/css/**"),
                        PathPatternRequestMatcher.pathPattern("/js/**"),
                        PathPatternRequestMatcher.pathPattern("/favicon.ico"),
                        PathPatternRequestMatcher.pathPattern("/login"),
                        PathPatternRequestMatcher.pathPattern("/logout"))),
                request -> !isScriptCall(request));

        HttpSessionRequestCache requestCache = new HttpSessionRequestCache();
        requestCache.setRequestMatcher(pageNavigation);
        return requestCache;
    }

    /**
     * Health and info, before every other chain (roadmap 9.5).
     *
     * <p><b>It needs a chain of its own or the probes are worse than useless.</b> {@code /actuator/**}
     * matches neither {@code /api/**} nor anything the browser chain treats specially, so without
     * this it lands on the session chain and an unauthenticated probe is answered with
     * {@code 302 Location: /login} — and {@code GET /login} answers {@code 200}. A load balancer
     * following that redirect would report a healthy application with its database down, which is
     * the same failure the API chain documents at length below.
     *
     * <p><b>Health is reachable without credentials, and that is the deliberate widening.</b> A
     * probe is a container or a load balancer; giving it a credential means putting one in the
     * infrastructure to read a status. What it can learn is limited instead:
     * {@code show-details=never} and {@code show-components=never} mean the answer is
     * {@code UP} or {@code DOWN} and nothing more — no component names, no drivers, no URLs. Beside
     * {@code health} and {@code info} only {@code prometheus} is exposed (roadmap 13.8), to whoever holds the
     * metrics' own token ({@link MetricsAuthorizationManager}) and nobody else, and everything else under
     * {@code /actuator} is refused here as well as unexposed, so adding an endpoint to the exposure
     * list cannot accidentally publish it.
     */
    @Bean
    @Order(0)
    public SecurityFilterChain actuatorSecurityFilterChain(HttpSecurity httpSecurity, MetricsAuthorizationManager metricsReader) throws Exception {
        return httpSecurity
                .securityMatcher("/actuator/**")
                .csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                PathPatternRequestMatcher.pathPattern("/actuator/health"),
                                PathPatternRequestMatcher.pathPattern("/actuator/health/**"),
                                PathPatternRequestMatcher.pathPattern("/actuator/info")).permitAll()
                        .requestMatchers(PathPatternRequestMatcher.pathPattern("/actuator/prometheus")).access(metricsReader)
                        .anyRequest().denyAll())
                // The status itself, not sendError: that is dispatched to /error, on the browser chain, and the machine
                // asking is sent to the login page - which Prometheus would read as its metrics.
                .exceptionHandling(refused -> refused.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.FORBIDDEN)))
                .build();
    }

    /**
     * Where a browser reports what the policy stopped (roadmap 13.24): from any page, the sign-in page and a
     * share link's too, so open; the browser sends it by itself, with no CSRF token; and with no session, so
     * that a page reporting in the background never keeps one alive.
     */
    @Bean
    @Order(0)
    public SecurityFilterChain cspReportSecurityFilterChain(HttpSecurity httpSecurity) throws Exception {
        return httpSecurity
                .securityMatcher(ContentSecurityPolicy.REPORT_PATH)
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .build();
    }

    /**
     * The machine-facing chain: HTTP Basic, stateless, no CSRF and no CORS.
     *
     * <p>The explicit {@link org.springframework.security.web.AuthenticationEntryPoint} is the whole
     * point of the {@code exceptionHandling} block, and it fixes a defect that was invisible from
     * the browser. {@code BasicAuthenticationEntryPoint} reports a failure with
     * {@code response.sendError(401)}, and {@code sendError} asks the servlet container for an ERROR
     * dispatch. That dispatch re-enters the filter chains as a request for {@code /error}, which no
     * longer matches {@code /api/**} — so the <em>session</em> chain handled it and its form-login
     * entry point turned the answer into {@code 302 Location: /login}. A caller with a bad password
     * got a redirect carrying a stale {@code WWW-Authenticate} header.
     *
     * <p>That was not merely untidy. {@code GET /login} answers 200, so any client that follows
     * redirects — Oracle's {@code UTL_HTTP}, which {@code apex_web_service} is built on, follows up
     * to three by default and re-issues them as GET — would see a final 200 and conclude that its
     * {@code DELETE} had succeeded when nothing had been deleted.
     *
     * <p>Writing the status with {@code setStatus} instead of {@code sendError} skips the error
     * dispatch entirely, so 401 stays 401.
     */
    /**
     * Permits RFC 4918 WebDAV HTTP methods ({@code PROPFIND}, {@code PROPPATCH}, {@code MKCOL},
     * {@code COPY}, {@code MOVE}, {@code LOCK}, {@code UNLOCK}) in addition to the standard HTTP
     * methods while keeping all other {@link StrictHttpFirewall} protections active (roadmap 13.19).
     */
    @Bean
    public HttpFirewall webDavAwareHttpFirewall() {
        StrictHttpFirewall firewall = new StrictHttpFirewall();
        firewall.setAllowedHttpMethods(List.of(
                "GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS", "PATCH",
                "PROPFIND", "PROPPATCH", "MKCOL", "COPY", "MOVE", "LOCK", "UNLOCK"));
        return firewall;
    }

    /**
     * The WebDAV network-drive surface ({@code /dav/**}, roadmap 13.19): HTTP Basic over HTTPS,
     * stateless, no cookies or CSRF, never anonymous, gated by {@code WEBDAV_ACCESS} (or {@code ADMIN})
     * and the shared lockout-protected {@link AuthenticationManager}.
     */
    @Bean
    @Order(0)
    public SecurityFilterChain davSecurityFilterChain(HttpSecurity httpSecurity,
                                                      AuthenticationManager authenticationManager,
                                                      com.hnp.filemanagement.webdav.WebDavService webDavService,
                                                      com.hnp.filemanagement.webdav.WebDavProperties webDavProperties,
                                                      com.hnp.filemanagement.identity.domain.UserService userService,
                                                      LoginAttempts loginAttempts, OtpSettingService otpSettings,
                                                      java.time.Clock clock) throws Exception {
        return httpSecurity
                .securityMatcher(com.hnp.filemanagement.webdav.WebDavService.MOUNT,
                        com.hnp.filemanagement.webdav.WebDavService.MOUNT + "/**")
                .csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().hasAnyAuthority("WEBDAV_ACCESS", "ADMIN"))
                .httpBasic(basic -> basic.authenticationEntryPoint(unauthorizedEntryPoint(BASIC_CHALLENGE)))
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint(unauthorizedEntryPoint(BASIC_CHALLENGE))
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                response.setStatus(HttpStatus.FORBIDDEN.value())))
                // No session: without this every request of a drive is a BCrypt or a bind to the directory.
                .authenticationManager(new RememberedCredentials(authenticationManager, userService, loginAttempts, clock,
                        otpSettings::asks))
                .addFilterAfter(new ForcePasswordChangeFilter(), AnonymousAuthenticationFilter.class)
                .addFilterAfter(new com.hnp.filemanagement.webdav.WebDavFilter(webDavService, webDavProperties),
                        AuthorizationFilter.class)
                .build();
    }

    /**
     * The S3-compatible surface (roadmap 9.10): {@code /s3/**}, authenticated by AWS Signature V4
     * with an S3 key ({@code S3AuthenticationFilter}) and nothing else - no session, no CSRF (a
     * signed request is its own proof), no Basic, no bearer. Refusals are S3's XML.
     */
    @Bean
    @Order(0)
    public SecurityFilterChain s3SecurityFilterChain(HttpSecurity httpSecurity, ApiKeyService apiKeyService,
                                                     java.time.Clock clock, SignInAudit signInAudit) throws Exception {
        return httpSecurity
                .securityMatcher(com.hnp.filemanagement.s3api.S3Controller.MOUNT + "/**")
                .csrf(csrf -> csrf.disable())
                .cors(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .addFilterBefore(new com.hnp.filemanagement.s3api.S3AuthenticationFilter(apiKeyService, clock,
                        com.hnp.filemanagement.s3api.S3Controller.MOUNT, signInAudit), BasicAuthenticationFilter.class)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint((request, response, e) -> com.hnp.filemanagement.s3api.S3Errors.write(
                                response, com.hnp.filemanagement.s3api.S3Errors.Error.ACCESS_DENIED, request.getRequestURI()))
                        .accessDeniedHandler((request, response, e) -> com.hnp.filemanagement.s3api.S3Errors.write(
                                response, com.hnp.filemanagement.s3api.S3Errors.Error.ACCESS_DENIED, request.getRequestURI())))
                .build();
    }

    /**
     * The machines' API ({@code /api/v1}, {@code /api/v2}): an API key, and nothing else (issue 130). A
     * person's password is not looked at, right or wrong - so neither a temporary password nor one
     * guessed here opens anything, and a guess cannot lock somebody's sign-in. No session either: a
     * page's own calls go to the {@code *Resource} handlers. The one exception is an integration's account the
     * operator named, until it has its key ({@link ApiPasswordAccounts}).
     */
    @Bean
    @Order(1)
    public SecurityFilterChain apiSecurityFilterChain(HttpSecurity httpSecurity, ApiKeyService apiKeyService,
                                                      SignInAudit signInAudit, UploadSpace uploadSpace,
                                                      ApiPasswordAccounts passwordAccounts,
                                                      AuthenticationManager authenticationManager) throws Exception {
        String challenge = passwordAccounts.isEmpty() ? KEY_CHALLENGE : BASIC_CHALLENGE;
        if (passwordAccounts.isEmpty()) {
            httpSecurity.httpBasic(AbstractHttpConfigurer::disable);
        } else {
            httpSecurity.httpBasic(basic -> basic.authenticationEntryPoint(unauthorizedEntryPoint(challenge)))
                    .authenticationManager(passwordAccounts.guard(authenticationManager))
                    .addFilterAfter(new ForcePasswordChangeFilter(), AnonymousAuthenticationFilter.class);
        }
        return httpSecurity
                .securityMatcher("/api/**")
                .csrf(csrf -> csrf.disable())
                .cors(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> {
                    auth.anyRequest().authenticated();
                })
                // The filter refuses nothing itself - it either authenticates or steps aside - so no
                // credential and a bad one get the same 401, from the entry point below.
                .addFilterBefore(new ApiKeyAuthenticationFilter(apiKeyService, signInAudit, passwordAccounts),
                        BasicAuthenticationFilter.class)
                .addFilterAfter(new UploadSpaceFilter(uploadSpace, maxRequestSize), AuthorizationFilter.class)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint(unauthorizedEntryPoint(challenge))
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                response.setStatus(HttpStatus.FORBIDDEN.value())))
                .build();
    }

    /**
     * Answers 401 by writing the status directly.
     *
     * <p>{@code setStatus} rather than {@code sendError} on purpose: {@code sendError} asks the
     * container for an ERROR dispatch, and that dispatch re-enters the filter chains as a request
     * for {@code /error}, which does not match {@code /api/**}. The session chain then took over and
     * redirected to the login page.
     */
    private static AuthenticationEntryPoint unauthorizedEntryPoint(String challenge) {
        return (request, response, authenticationException) -> {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
        };
    }

}

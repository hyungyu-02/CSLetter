package dev.csletter.auth;

import dev.csletter.admin.AdminAccess;
import dev.csletter.settings.RuntimeSettings;
import dev.csletter.user.*;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.ott.GenerateOneTimeTokenRequest;
import org.springframework.security.authentication.ott.OneTimeTokenAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.LogoutFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class SecurityConfig {
    static final Duration LOGIN_SESSION = Duration.ofDays(30);

    @Bean
    Clock authClock() {
        return Clock.systemUTC();
    }

    @Bean
    UserDetailsService authUsers(UserRepository users) {
        return email -> users.findByEmail(email)
                .filter(user -> user.getEmailVerifiedAt() != null)
                .map(user -> new UserPrincipal(user.getId(), user.getEmail()))
                .orElseThrow(() -> new UsernameNotFoundException("User unavailable"));
    }

    @Bean
    SecurityFilterChain security(
            HttpSecurity http,
            JdbcMagicLinkService tokens,
            MagicLinkDeliveryHandler mail,
            RateLimitService limits,
            AuthProperties properties,
            Environment environment,
            @Value("${server.servlet.session.cookie.secure}") boolean secureCookie,
            UserRepository users,
            @Value("${csletter.auth.global-limit:300}") int globalLimit,
            AdminAccess admins,
            RuntimeSettings settings)
            throws Exception {
        validateConfiguration(environment, properties, secureCookie, globalLimit);
        configureAccess(http, environment, admins);
        configureBrowserSecurity(http);
        configureErrors(http, admins);
        configureLogin(http, tokens, mail, admins);
        configureFilters(http, limits, settings, globalLimit, users);
        return http.build();
    }

    private void validateConfiguration(
            Environment environment, AuthProperties properties, boolean secureCookie, int globalLimit) {
        if (environment.matchesProfiles("prod")
                && (!properties.baseUrl().getScheme().equals("https") || !secureCookie)) {
            throw new IllegalArgumentException("Production requires HTTPS auth URL and Secure session cookies");
        }
        if (globalLimit < 1) throw new IllegalArgumentException("Global auth mail limit must be positive");
    }

    private void configureAccess(HttpSecurity http, Environment environment, AdminAccess admins) throws Exception {
        // Prometheus 스크레이프는 공개 서버 포트가 아닌 분리된 관리 포트(내부 Docker 네트워크)로 들어온 요청만 허용합니다.
        // 관리 포트를 분리하지 않으면 모든 요청이 공개 포트로 들어오므로 아래 denyAll이 적용됩니다.
        RequestMatcher managementPort = request -> {
            Integer server = environment.getProperty("local.server.port", Integer.class);
            return server != null && server > 0 && request.getLocalPort() != server;
        };
        var prometheus = PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/actuator/prometheus");
        http.authorizeHttpRequests(authorize -> authorize
                // 이미 처리가 끝난 요청의 오류 화면(static/error)입니다. 막으면 실제 상태 코드 대신 401이 나갑니다.
                .dispatcherTypeMatchers(DispatcherType.ERROR)
                .permitAll()
                .requestMatchers(
                        "/admin",
                        "/admin/",
                        "/archive",
                        "/archive/",
                        "/auth",
                        "/auth/",
                        "/subscription",
                        "/subscription/")
                .permitAll()
                .requestMatchers(new AndRequestMatcher(prometheus, managementPort))
                .permitAll()
                .requestMatchers("/actuator/prometheus", "/actuator/prometheus/**")
                .denyAll()
                .requestMatchers("/actuator/metrics", "/actuator/metrics/**")
                .denyAll()
                .requestMatchers(publicResources())
                .permitAll()
                // 화면 파일에는 데이터가 없습니다. 데이터와 조작은 모두 이 경로에서 관리자만 허용합니다.
                .requestMatchers("/api/admin/**")
                .access(admins)
                .anyRequest()
                .authenticated());
    }

    private static String[] publicResources() {
        return new String[] {
            "/",
            "/index.html",
            "/sample.html",
            "/privacy.html",
            "/privacy.js",
            "/api/public/service-info",
            "/account.html",
            "/account.js",
            "/actuator/health",
            "/api/auth/csrf",
            "/api/auth/magic-links",
            "/api/auth/magic-links/verify",
            "/api/auth/magic-links/preview",
            "/auth/index.html",
            "/auth/confirm.html",
            "/auth/auth.js",
            "/auth/session.js",
            "/auth/auth.css",
            "/subscription/index.html",
            "/subscription/subscription.js",
            "/subscription/subscription.css",
            "/archive/index.html",
            "/archive/letter.html",
            "/archive/archive.js",
            "/archive/letter.js",
            "/archive/archive.css",
            "/email/unsubscribe.html",
            "/email/unsubscribe.js",
            "/api/email/unsubscribe",
            "/api/email/unsubscribe/one-click/*",
            "/api/email/webhooks/resend",
            "/admin/index.html",
            "/admin/admin.js",
            "/admin/charts.js",
            "/admin/admin.css",
            "/favicon.ico",
            "/brand/**"
        };
    }

    private void configureBrowserSecurity(HttpSecurity http) throws Exception {
        http.csrf(csrf -> csrf.ignoringRequestMatchers(
                        PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/email/webhooks/resend"),
                        PathPatternRequestMatcher.withDefaults()
                                .matcher(HttpMethod.POST, "/api/email/unsubscribe/one-click/{token}")))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionFixation(fixation -> fixation.changeSessionId()))
                .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                                "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"))
                        .referrerPolicy(
                                referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)));
    }

    private void configureErrors(HttpSecurity http, AdminAccess admins) throws Exception {
        http.exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) -> {
                    // 화면 파일은 모두 공개라, 브라우저로 연 그 밖의 주소는 없는 페이지입니다.
                    if (pageVisit(request)) response.sendError(404);
                    else AuthResponses.write(response, 401, "UNAUTHENTICATED");
                })
                .accessDeniedHandler((request, response, exception) -> AuthResponses.write(
                        response,
                        403,
                        request.getRequestURI().startsWith(request.getContextPath() + "/api/admin/")
                                        && admins.needsLogin(
                                                SecurityContextHolder.getContext()
                                                        .getAuthentication(),
                                                request)
                                ? "ADMIN_LOGIN_REQUIRED"
                                : "FORBIDDEN")));
    }

    private void configureLogin(
            HttpSecurity http, JdbcMagicLinkService tokens, MagicLinkDeliveryHandler mail, AdminAccess admins)
            throws Exception {
        http.oneTimeTokenLogin(ott -> ott.tokenService(tokens)
                        .tokenGeneratingUrl("/api/auth/magic-links")
                        .loginProcessingUrl("/api/auth/magic-links/verify")
                        .showDefaultSubmitPage(false)
                        .generateRequestResolver(request ->
                                new GenerateOneTimeTokenRequest(new User(request.getParameter("email")).getEmail()))
                        .authenticationConverter(request -> new OneTimeTokenAuthenticationToken(
                                request.getParameter("token") == null ? "" : request.getParameter("token")))
                        .tokenGenerationSuccessHandler(mail)
                        .successHandler((request, response, authentication) -> {
                            // 로그인한 세션만 오래 유지합니다. 익명 세션(CSRF용)은 기본 30분이라 메모리에 쌓이지 않습니다.
                            request.getSession().setMaxInactiveInterval((int) LOGIN_SESSION.toSeconds());
                            admins.loggedIn(request);
                            AuthResponses.write(response, 200, "AUTHENTICATED");
                        })
                        .failureHandler((request, response, exception) ->
                                AuthResponses.write(response, 401, "INVALID_MAGIC_LINK")))
                .logout(logout -> logout.logoutUrl("/api/auth/logout")
                        .deleteCookies("CSLETTER_SESSION")
                        .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)));
    }

    private void configureFilters(
            HttpSecurity http,
            RateLimitService limits,
            RuntimeSettings settings,
            int globalLimit,
            UserRepository users) {
        http.addFilterBefore(
                        new AuthRequestFilter(
                                limits, () -> settings.number(RuntimeSettings.Key.AUTH_GLOBAL_LIMIT, globalLimit)),
                        LogoutFilter.class)
                .addFilterAfter(
                        new ExistingAccountFilter(users),
                        org.springframework.security.web.authentication.AnonymousAuthenticationFilter.class);
    }

    private static boolean pageVisit(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length()),
                accept = request.getHeader("Accept");
        return request.getMethod().equals("GET")
                && accept != null
                && accept.contains("text/html")
                && !path.startsWith("/api/")
                && !path.startsWith("/actuator");
    }
}

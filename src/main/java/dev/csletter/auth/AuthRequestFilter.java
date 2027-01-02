package dev.csletter.auth;

import dev.csletter.user.User;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.function.IntSupplier;
import org.springframework.web.filter.OncePerRequestFilter;

final class AuthRequestFilter extends OncePerRequestFilter {
    private final RateLimitService limits;
    private final IntSupplier globalMaximum;

    AuthRequestFilter(RateLimitService limits, IntSupplier globalMaximum) {
        this.limits = limits;
        this.globalMaximum = globalMaximum;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean generate =
                path.equals("/api/auth/magic-links") && request.getMethod().equals("POST");
        boolean verify = path.equals("/api/auth/magic-links/verify")
                && request.getMethod().equals("POST");
        boolean preview = path.equals("/api/auth/magic-links/preview")
                && request.getMethod().equals("POST");
        boolean csrf = path.equals("/api/auth/csrf") && request.getMethod().equals("GET");
        if (!(generate || verify || preview || csrf)) {
            chain.doFilter(request, response);
            return;
        }
        String scope = generate ? "generate-ip" : verify ? "verify-ip" : preview ? "preview-ip" : "csrf-ip";
        // 학교·회사처럼 IP를 함께 쓰는 곳을 고려한 15분 기준입니다. 가입 한 번에 verify·preview 1회, csrf 4회쯤 쓰므로 함께 맞춥니다.
        int maximum = generate ? 50 : verify ? 100 : preview ? 100 : 300;
        if (!limits.allow(scope, request.getRemoteAddr(), maximum)) {
            response.setHeader("Retry-After", "900");
            AuthResponses.write(response, 429, "AUTH_RATE_LIMITED");
            return;
        }
        if (generate) {
            if (!"true".equals(request.getParameter("privacyConsent"))
                    || !"true".equals(request.getParameter("overseasConsent"))
                    || !"true".equals(request.getParameter("ageConfirmed"))) {
                AuthResponses.write(response, 400, "CONSENT_REQUIRED");
                return;
            }
            String email;
            try {
                email = new User(request.getParameter("email")).getEmail();
            } catch (IllegalArgumentException invalid) {
                AuthResponses.write(response, 400, "INVALID_EMAIL");
                return;
            }
            if (!limits.allow("generate-email", email, 3)) {
                response.setHeader("Retry-After", "900");
                AuthResponses.write(response, 429, "AUTH_RATE_LIMITED");
                return;
            }
            if (!limits.allow("generate-global", "all", globalMaximum.getAsInt())) {
                response.setHeader("Retry-After", "900");
                AuthResponses.write(response, 429, "AUTH_RATE_LIMITED");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}

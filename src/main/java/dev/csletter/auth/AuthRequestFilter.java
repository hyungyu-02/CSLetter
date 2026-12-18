package dev.csletter.auth;

import dev.csletter.user.User;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

final class AuthRequestFilter extends OncePerRequestFilter {
    private final RateLimitService limits;
    AuthRequestFilter(RateLimitService limits) { this.limits = limits; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean generate = path.equals("/api/auth/magic-links") && request.getMethod().equals("POST");
        boolean verify = path.equals("/api/auth/magic-links/verify") && request.getMethod().equals("POST");
        boolean preview = path.equals("/api/auth/magic-links/preview") && request.getMethod().equals("POST");
        boolean csrf = path.equals("/api/auth/csrf") && request.getMethod().equals("GET");
        if (!(generate || verify || preview || csrf)) { chain.doFilter(request, response); return; }
        String scope = generate ? "generate-ip" : verify ? "verify-ip" : preview ? "preview-ip" : "csrf-ip";
        int maximum = generate ? 10 : verify ? 20 : preview ? 20 : 60;
        if (!limits.allow(scope, request.getRemoteAddr(), maximum)) {
            response.setHeader("Retry-After", "900");
            AuthResponses.write(response, 429, "AUTH_RATE_LIMITED");
            return;
        }
        if (generate) {
            if(!"true".equals(request.getParameter("privacyConsent")) || !"true".equals(request.getParameter("overseasConsent"))
                    || !"true".equals(request.getParameter("ageConfirmed"))) {
                AuthResponses.write(response,400,"CONSENT_REQUIRED"); return;
            }
            String email;
            try { email = new User(request.getParameter("email")).getEmail(); }
            catch (IllegalArgumentException invalid) { AuthResponses.write(response, 400, "INVALID_EMAIL"); return; }
            if (!limits.allow("generate-email", email, 3)) {
                response.setHeader("Retry-After", "900");
                AuthResponses.write(response, 429, "AUTH_RATE_LIMITED");
                return;
            }
            if(!limits.allow("generate-global","all",30)) {
                response.setHeader("Retry-After","900"); AuthResponses.write(response,429,"AUTH_RATE_LIMITED"); return;
            }
        }
        chain.doFilter(request, response);
    }
}

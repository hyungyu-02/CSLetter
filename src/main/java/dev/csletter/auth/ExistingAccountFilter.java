package dev.csletter.auth;

import dev.csletter.user.UserRepository;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** 탈퇴 전 다른 브라우저에서 만든 세션도 다음 요청에서 무효화합니다. */
final class ExistingAccountFilter extends OncePerRequestFilter {
    private final UserRepository users;

    ExistingAccountFilter(UserRepository users) {
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal user && !users.existsById(user.userId())) {
            var session = request.getSession(false);
            if (session != null) session.invalidate();
            SecurityContextHolder.clearContext();
            AuthResponses.write(response, 401, "UNAUTHENTICATED");
            return;
        }
        chain.doFilter(request, response);
    }
}

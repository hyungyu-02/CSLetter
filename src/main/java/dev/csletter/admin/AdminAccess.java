package dev.csletter.admin;

import dev.csletter.auth.UserPrincipal;
import dev.csletter.user.User;
import jakarta.servlet.http.HttpServletRequest;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authorization.*;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

/**
 * 관리자 판별. ADMIN_EMAILS에 있는 주소로 메일 링크 로그인을 마친 계정만 관리자입니다.
 *
 * <p>권한을 세션이나 DB에 저장하지 않고 요청마다 계산하므로, 목록에서 빼고 재시작하면 바로 막힙니다.
 * 일반 로그인은 30일 유지되지만 관리자 기능은 로그인 후 12시간까지만 허용합니다.
 */
@Component
public class AdminAccess implements AuthorizationManager<RequestAuthorizationContext> {
    public static final String LOGIN_AT = "CSLETTER_LOGIN_AT";
    static final Duration FRESH = Duration.ofHours(12);
    private final Set<String> emails;
    private final Clock clock;

    public AdminAccess(@Value("${csletter.admin.emails:}") String emails, Clock clock) {
        this.emails = Arrays.stream(emails.split(","))
                .filter(email -> !email.isBlank())
                .map(email -> new User(email).getEmail())
                .collect(Collectors.toUnmodifiableSet());
        this.clock = clock;
    }

    @Override
    public AuthorizationDecision check(Supplier<Authentication> authentication, RequestAuthorizationContext context) {
        return new AuthorizationDecision(isAdmin(authentication.get()) && recentLogin(context.getRequest()));
    }

    public void loggedIn(HttpServletRequest request) {
        request.getSession().setAttribute(LOGIN_AT, clock.instant());
    }

    /** 관리자이지만 로그인한 지 오래되어 막힌 경우. 화면이 재로그인을 안내할 수 있게 구분합니다. */
    public boolean needsLogin(Authentication authentication, HttpServletRequest request) {
        return isAdmin(authentication) && !recentLogin(request);
    }

    public boolean isAdminEmail(String email) {
        return emails.contains(email);
    }

    private boolean isAdmin(Authentication authentication) {
        return authentication != null
                && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof UserPrincipal user
                && emails.contains(user.email());
    }

    private boolean recentLogin(HttpServletRequest request) {
        var session = request.getSession(false);
        return session != null
                && session.getAttribute(LOGIN_AT) instanceof Instant at
                && clock.instant().isBefore(at.plus(FRESH));
    }
}

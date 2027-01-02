package dev.csletter.auth;

import dev.csletter.admin.AdminAccess;
import dev.csletter.subscription.*;
import dev.csletter.user.UserRepository;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
public class AuthController {
    private final UserRepository users;
    private final JdbcMagicLinkService tokens;
    private final SubscriptionRepository subscriptions;
    private final AdminAccess admins;

    public AuthController(
            UserRepository users,
            JdbcMagicLinkService tokens,
            SubscriptionRepository subscriptions,
            AdminAccess admins) {
        this.users = users;
        this.tokens = tokens;
        this.subscriptions = subscriptions;
        this.admins = admins;
    }

    @GetMapping("/api/auth/csrf")
    public CsrfResponse csrf(CsrfToken token) {
        return new CsrfResponse(token.getHeaderName(), token.getParameterName(), token.getToken());
    }

    @GetMapping("/api/me")
    public ResponseEntity<MeResponse> me(@AuthenticationPrincipal UserPrincipal principal) {
        return users.findById(principal.userId())
                .map(user -> ResponseEntity.ok(new MeResponse(
                        user.getId(),
                        user.getEmail(),
                        user.getEmailVerifiedAt() != null,
                        subscriptions
                                .findByUserId(user.getId())
                                .map(Subscription::getStatus)
                                .orElse(null),
                        admins.isAdminEmail(user.getEmail()))))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
    }

    /** 확인 화면에서 "어떤 이메일로 로그인되는지" 보여 주기 위한 조회입니다. 토큰은 소비하지 않습니다. */
    @PostMapping("/api/auth/magic-links/preview")
    public ResponseEntity<?> preview(@RequestParam(required = false) String token) {
        return tokens.preview(token)
                .<ResponseEntity<?>>map(email ->
                        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PreviewResponse(email)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .cacheControl(CacheControl.noStore())
                        .body(java.util.Map.of("code", "INVALID_MAGIC_LINK")));
    }

    public record PreviewResponse(String email) {}

    public record CsrfResponse(String headerName, String parameterName, String token) {}
    /** 화면이 회원 상태에 맞는 안내를 고르는 데 씁니다. 구독이 없으면 subscription은 null입니다. admin은 표시용이며 권한은 서버가 따로 확인합니다. */
    public record MeResponse(
            UUID id, String email, boolean emailVerified, SubscriptionStatus subscription, boolean admin) {}
}

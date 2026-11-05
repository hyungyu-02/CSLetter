package dev.csletter.auth;

import dev.csletter.user.UserRepository;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
public class AuthController {
    private final UserRepository users;
    public AuthController(UserRepository users) { this.users = users; }

    @GetMapping("/api/auth/csrf")
    public CsrfResponse csrf(CsrfToken token) { return new CsrfResponse(token.getHeaderName(), token.getParameterName(), token.getToken()); }

    @GetMapping("/api/me")
    public ResponseEntity<MeResponse> me(@AuthenticationPrincipal UserPrincipal principal) {
        return users.findById(principal.userId())
                .map(user -> ResponseEntity.ok(new MeResponse(user.getId(), user.getEmail(), user.getEmailVerifiedAt() != null)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
    }

    public record CsrfResponse(String headerName, String parameterName, String token) {}
    public record MeResponse(UUID id, String email, boolean emailVerified) {}
}

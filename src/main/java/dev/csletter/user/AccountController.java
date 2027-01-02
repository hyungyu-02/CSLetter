package dev.csletter.user;

import dev.csletter.auth.UserPrincipal;
import dev.csletter.email.EmailProblem;
import jakarta.servlet.http.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

@RestController
public class AccountController {
    private final AccountDeletionService accounts;

    public AccountController(AccountDeletionService accounts) {
        this.accounts = accounts;
    }

    public record Confirmation(String confirmation) {}

    @DeleteMapping("/api/me")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal UserPrincipal user,
            @RequestBody Confirmation confirmation,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (!"DELETE".equals(confirmation.confirmation())) throw new EmailProblem(400, "DELETE_CONFIRMATION_REQUIRED");
        accounts.delete(user.userId());
        var session = request.getSession(false);
        if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
        var cookie = new Cookie("CSLETTER_SESSION", "");
        cookie.setPath("/");
        cookie.setMaxAge(0);
        cookie.setHttpOnly(true);
        cookie.setSecure(request.isSecure());
        cookie.setAttribute("SameSite", "Lax");
        response.addCookie(cookie);
        return ResponseEntity.noContent().build();
    }
}

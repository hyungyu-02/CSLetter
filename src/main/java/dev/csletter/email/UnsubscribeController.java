package dev.csletter.email;

import dev.csletter.delivery.DispatchStore;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
public class UnsubscribeController {
    private final UnsubscribeTokens tokens;
    private final DispatchStore store;

    public UnsubscribeController(UnsubscribeTokens tokens, DispatchStore store) {
        this.tokens = tokens;
        this.store = store;
    }

    public record PauseRequest(String token) {}

    @PostMapping("/api/email/unsubscribe")
    public ResponseEntity<Void> pause(@RequestBody PauseRequest request) {
        store.unsubscribe(tokens.verify(request.token()));
        return ResponseEntity.noContent().build();
    }
    // RFC 8058: 이 POST만 CSRF 제외입니다. 유효한 서명 토큰과 정확한 폼 값이 필수입니다.
    @GetMapping("/api/email/unsubscribe/one-click/{token}")
    public ResponseEntity<Void> preview() {
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/api/email/unsubscribe/one-click/{token}", consumes = "application/x-www-form-urlencoded")
    public ResponseEntity<Void> oneClick(
            @PathVariable String token, @RequestParam(name = "List-Unsubscribe", required = false) String action) {
        if (!"One-Click".equals(action)) throw new EmailProblem(400, "INVALID_UNSUBSCRIBE_REQUEST");
        store.unsubscribe(tokens.verify(token));
        return ResponseEntity.noContent().build();
    }
}

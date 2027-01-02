package dev.csletter.email;

import dev.csletter.auth.UserPrincipal;
import dev.csletter.delivery.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("(local | test) & !prod")
public class DevelopmentEmailController {
    private final DevelopmentEmailFixture fixture;
    private final LetterDispatchService dispatch;
    private final LetterDeliveryRepository deliveries;
    private final JdbcTemplate jdbc;

    public DevelopmentEmailController(
            DevelopmentEmailFixture fixture,
            LetterDispatchService dispatch,
            LetterDeliveryRepository deliveries,
            JdbcTemplate jdbc) {
        this.fixture = fixture;
        this.dispatch = dispatch;
        this.deliveries = deliveries;
        this.jdbc = jdbc;
    }

    @GetMapping("/dev/email")
    public ResponseEntity<Resource> page() {
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(new ClassPathResource("dev/email.html"));
    }

    @GetMapping("/dev/email.js")
    public ResponseEntity<Resource> script() {
        return ResponseEntity.ok()
                .contentType(MediaType.valueOf("text/javascript"))
                .body(new ClassPathResource("dev/email.js"));
    }

    @PostMapping("/api/dev/email/fixture")
    public Map<String, String> fixture(@AuthenticationPrincipal UserPrincipal principal) {
        fixture.create(principal);
        return Map.of("code", "FIXTURE_READY");
    }

    @PostMapping("/api/dev/email/send-next")
    public DispatchStore.DispatchInfo send(@AuthenticationPrincipal UserPrincipal principal) {
        fixture.require(principal);
        return dispatch.sendManual(principal.userId()).orElseThrow(() -> new EmailProblem(409, "NO_SENDABLE_LETTER"));
    }

    @PostMapping("/api/dev/email/deliveries/{id}/retry")
    public DispatchStore.DispatchInfo retry(@AuthenticationPrincipal UserPrincipal principal, @PathVariable UUID id) {
        fixture.require(principal);
        if (!deliveries.findOwnerId(id).filter(principal.userId()::equals).isPresent())
            throw new EmailProblem(404, "DELIVERY_NOT_FOUND");
        return dispatch.retry(id);
    }

    @GetMapping("/api/dev/email/deliveries")
    public List<Map<String, Object>> status(@AuthenticationPrincipal UserPrincipal principal) {
        fixture.require(principal);
        return jdbc.queryForList(
                "SELECT d.id,d.status,d.attempt_count,s.failure_kind,s.retry_at,s.provider_message_id,s.outcome FROM letter_deliveries d LEFT JOIN delivery_dispatches s ON s.delivery_id=d.id WHERE d.user_id=? ORDER BY d.created_at",
                principal.userId());
    }
}

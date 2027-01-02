package dev.csletter.subscription;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import dev.csletter.auth.UserPrincipal;
import java.net.URI;
import java.time.DayOfWeek;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/me/subscription")
public class SubscriptionController {
    private final SubscriptionService service;

    public SubscriptionController(SubscriptionService service) {
        this.service = service;
    }

    // Set으로 역직렬화하면 중복 입력이 사라지므로 List로 검증합니다.
    public record ScheduleRequest(List<DayOfWeek> weekdays, Boolean consent) {
        @JsonAnySetter
        public void rejectUnknown(String name, Object value) {
            throw new IllegalArgumentException("Unknown subscription field");
        }
    }

    @GetMapping
    public SubscriptionView get(@AuthenticationPrincipal UserPrincipal user) {
        return service.get(user.userId());
    }

    @PostMapping
    public ResponseEntity<SubscriptionView> create(
            @AuthenticationPrincipal UserPrincipal user, @RequestBody ScheduleRequest request) {
        if (!Boolean.TRUE.equals(request.consent()))
            throw new SubscriptionProblem(400, "SUBSCRIPTION_CONSENT_REQUIRED");
        return ResponseEntity.created(URI.create("/api/me/subscription"))
                .body(service.createConsented(user.userId(), request.weekdays()));
    }

    @PutMapping("/schedule")
    public SubscriptionView schedule(
            @AuthenticationPrincipal UserPrincipal user, @RequestBody ScheduleRequest request) {
        return service.updateSchedule(user.userId(), request.weekdays());
    }

    @PatchMapping("/pause")
    public SubscriptionView pause(@AuthenticationPrincipal UserPrincipal user) {
        return service.pauseSubscription(user.userId());
    }

    @PatchMapping("/resume")
    public SubscriptionView resume(@AuthenticationPrincipal UserPrincipal user) {
        return service.resumeSubscription(user.userId());
    }
}

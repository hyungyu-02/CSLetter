package dev.csletter.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.svix.Webhook;
import dev.csletter.delivery.DispatchStore;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
public class ResendWebhookController {
    private final EmailProperties properties;
    private final ObjectMapper json;
    private final DispatchStore store;
    private final dev.csletter.auth.AuthMailStore authMail;

    public ResendWebhookController(
            EmailProperties properties,
            ObjectMapper json,
            DispatchStore store,
            dev.csletter.auth.AuthMailStore authMail) {
        this.properties = properties;
        this.json = json;
        this.store = store;
        this.authMail = authMail;
    }

    @PostMapping("/api/email/webhooks/resend")
    public ResponseEntity<Void> webhook(@RequestHeader HttpHeaders headers, @RequestBody String raw) {
        if (properties.webhookSecret().isBlank()) throw new EmailProblem(503, "WEBHOOK_NOT_CONFIGURED");
        if (raw.length() > 65536) throw new EmailProblem(413, "WEBHOOK_TOO_LARGE");
        try {
            new Webhook(properties.webhookSecret()).verify(raw, headers);
        } catch (Exception exception) {
            throw new EmailProblem(400, "INVALID_WEBHOOK_SIGNATURE");
        }
        String eventId = headers.getFirst("svix-id");
        try {
            var event = json.readTree(raw);
            String type = event.path("type").asText();
            String message = event.path("data").path("email_id").asText();
            Instant at = Instant.parse(event.path("created_at").asText());
            if (eventId == null
                    || eventId.isBlank()
                    || eventId.length() > 200
                    || message.isBlank()
                    || message.length() > 200
                    || !type.matches("email\\.[a-z_]{1,30}")) throw new IllegalArgumentException();
            boolean hard =
                    event.path("data").path("bounce").path("type").asText().equalsIgnoreCase("Permanent");
            UUID correlation = null;
            var tags = event.path("data").path("tags");
            String tag = tags.path("csletter_delivery").asText();
            if (tags.isArray())
                for (var item : tags)
                    if (item.path("name").asText().equals("csletter_delivery"))
                        tag = item.path("value").asText();
            if (!tag.isBlank()) {
                try {
                    correlation = UUID.fromString(tag);
                } catch (IllegalArgumentException ignored) {
                }
            }
            store.event(eventId, message, type, at, hard, correlation);
            String authTag = tags.path("csletter_auth").asText();
            if (tags.isArray())
                for (var item : tags)
                    if (item.path("name").asText().equals("csletter_auth"))
                        authTag = item.path("value").asText();
            UUID authId = null;
            try {
                if (!authTag.isBlank()) authId = UUID.fromString(authTag);
            } catch (IllegalArgumentException ignored) {
            }
            authMail.event(message, authId);
        } catch (EmailProblem exception) {
            throw exception;
        } catch (org.springframework.dao.DataAccessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new EmailProblem(400, "INVALID_WEBHOOK_EVENT");
        }
        return ResponseEntity.noContent().build();
    }
}

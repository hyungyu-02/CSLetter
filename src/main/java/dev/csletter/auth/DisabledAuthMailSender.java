package dev.csletter.auth;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("!local | prod")
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "csletter.email.provider",
        havingValue = "disabled",
        matchIfMissing = true)
public class DisabledAuthMailSender implements AuthMailSender {
    @Override
    public void send(String email, String magicLink) {
        throw new IllegalStateException("External auth email provider is not configured");
    }
}

package dev.csletter.common;

import dev.csletter.auth.PrivacyNotice;
import dev.csletter.user.User;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;

@RestController
public class PublicServiceConfig {
    private final String operator, contact;

    public PublicServiceConfig(
            @Value("${csletter.public.operator:개인 개발자 (로컬)}") String operator,
            @Value("${csletter.public.contact:local@example.invalid}") String contact) {
        this.operator = operator;
        this.contact = contact;
    }

    @GetMapping("/api/public/service-info")
    public Map<String, String> info() {
        return Map.of("operator", operator, "contact", contact, "privacyVersion", PrivacyNotice.VERSION);
    }

    @Component
    @Profile("prod")
    static class ProductionChecks {
        ProductionChecks(
                @Value("${csletter.public.operator:}") String operator,
                @Value("${csletter.public.contact:}") String contact,
                @Value("${server.tomcat.remoteip.internal-proxies:}") String proxies,
                @Value("${csletter.email.provider:disabled}") String mailProvider,
                @Value("${csletter.email.reply-to:}") String replyTo) {
            if (operator.isBlank()
                    || contact.isBlank()
                    || contact.endsWith(".invalid")
                    || !mailProvider.equals("resend"))
                throw new IllegalArgumentException("Production requires operator, reachable contact and Resend");
            new User(contact);
            new User(replyTo);
            if (proxies.isBlank()
                    || proxies.equals("(?!)")
                    || Pattern.compile(proxies).matcher("198.51.100.1").matches())
                throw new IllegalArgumentException("Configure exact trusted Traefik IP regex");
        }
    }
}

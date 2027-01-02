package dev.csletter.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.auth.AuthProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Base64;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.mail.javamail.JavaMailSender;

@Configuration
@EnableConfigurationProperties(EmailProperties.class)
public class EmailConfig {
    @Bean
    LetterMailProvider letterMailProvider(
            EmailProperties properties,
            Environment environment,
            ObjectMapper json,
            org.springframework.beans.factory.ObjectProvider<JavaMailSender> mail,
            AuthProperties auth) {
        return switch (properties.provider()) {
            case "mailpit" -> {
                if (!environment.matchesProfiles("local") || environment.matchesProfiles("prod"))
                    throw new IllegalArgumentException("Mailpit requires local profile");
                yield new MailpitLetterProvider(mail.getObject(), json);
            }
            case "resend" -> {
                if (environment.matchesProfiles("local")
                        || properties.apiKey().isBlank()
                        || properties.webhookSecret().isBlank()
                        || !auth.baseUrl().getScheme().equals("https")
                        || Base64.getDecoder().decode(properties.linkSecret()).length < 32) {
                    throw new IllegalArgumentException(
                            "Resend requires API key, webhook secret, HTTPS base URL and strong link secret outside local");
                }
                try {
                    new com.svix.Webhook(properties.webhookSecret());
                } catch (Exception exception) {
                    throw new IllegalArgumentException("Invalid Resend webhook secret");
                }
                yield new ResendMailProvider(
                        HttpClient.newBuilder()
                                .connectTimeout(Duration.ofSeconds(5))
                                .build(),
                        URI.create("https://api.resend.com/"),
                        properties.apiKey(),
                        json,
                        Duration.ofSeconds(15));
            }
            case "disabled" ->
                new LetterMailProvider() {
                    public String name() {
                        return "disabled";
                    }

                    public boolean supportsIdempotency() {
                        return false;
                    }

                    public ProviderResult send(String payload, String key) {
                        return ProviderResult.failure(ProviderResult.Kind.PERMANENT, "PROVIDER_DISABLED");
                    }
                };
            default -> throw new IllegalArgumentException("Unknown letter mail provider");
        };
    }
}

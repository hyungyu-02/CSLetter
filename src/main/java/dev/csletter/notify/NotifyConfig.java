package dev.csletter.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

@Configuration
@EnableConfigurationProperties(NotifyProperties.class)
public class NotifyConfig {
    @Bean
    LetterNotifier letterNotifier(NotifyProperties properties, ObjectMapper json, MeterRegistry registry) {
        if (!properties.discordEnabled()) return LetterNotifier.DISABLED;
        var client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        return new DiscordLetterNotifier(
                client,
                URI.create(properties.discordLetterWebhookUrl()),
                json,
                Duration.ofSeconds(10),
                Duration.ofSeconds(5),
                registry);
    }
}

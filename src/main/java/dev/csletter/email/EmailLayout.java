package dev.csletter.email;

import java.nio.charset.StandardCharsets;
import org.jsoup.nodes.Entities;
import org.springframework.core.io.ClassPathResource;

/** Shared email shell; content must already be escaped or sanitized by its renderer. */
public final class EmailLayout {
    private final String template = read("email/layout.html");

    public String wrap(String preview, String content) {
        return template.formatted(Entities.escape(preview), content);
    }

    public static String read(String resource) {
        try (var input = new ClassPathResource(resource).getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception failure) {
            throw new IllegalStateException("Email template cannot be loaded");
        }
    }
}

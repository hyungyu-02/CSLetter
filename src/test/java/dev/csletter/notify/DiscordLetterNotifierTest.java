package dev.csletter.notify;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.*;

class DiscordLetterNotifierTest {
    HttpServer server;
    final List<String> bodies = new CopyOnWriteArrayList<>();
    final Deque<Integer> statuses = new ArrayDeque<>();
    final ObjectMapper json = new ObjectMapper();
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/webhooks/1/token", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int status;
            synchronized (statuses) {
                status = statuses.isEmpty() ? 204 : statuses.poll();
            }
            byte[] body = status == 429 ? "{\"retry_after\":0.05}".getBytes() : new byte[0];
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            if (body.length > 0) exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    DiscordLetterNotifier notifier() {
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/webhooks/1/token");
        return new DiscordLetterNotifier(
                HttpClient.newHttpClient(), uri, json, Duration.ofSeconds(2), Duration.ofSeconds(1), registry);
    }

    GeneratedLetter letter(int length) {
        return new GeneratedLetter(1000, "자료구조", "Deque란?", "본문 ".repeat(length / 3), 1, 1, Instant.now());
    }

    double count(String result) {
        return registry.get("csletter.notify.discord.messages")
                .tag("result", result)
                .counter()
                .count();
    }

    @Test
    void sendsEveryPartInOrder() throws Exception {
        notifier().letterGenerated(letter(9000));
        assertThat(bodies).hasSizeGreaterThan(1);
        assertThat(json.readTree(bodies.getFirst())
                        .path("embeds")
                        .get(0)
                        .path("title")
                        .asText())
                .isEqualTo("📬 Deque란?");
        assertThat(count("sent")).isEqualTo(bodies.size());
        assertThat(count("failed")).isZero();
    }

    @Test
    void retriesOnceAfterRateLimit() {
        synchronized (statuses) {
            statuses.add(429);
        }
        notifier().letterGenerated(letter(300));
        assertThat(bodies).hasSize(2);
        assertThat(count("sent")).isEqualTo(1);
    }

    @Test
    void stopsOnErrorAndNeverThrows() {
        synchronized (statuses) {
            statuses.add(500);
        }
        assertThatCode(() -> notifier().letterGenerated(letter(9000))).doesNotThrowAnyException();
        assertThat(bodies).hasSize(1);
        assertThat(count("sent")).isZero();
        assertThat(count("failed")).isGreaterThan(1);
    }

    @Test
    void unreachableWebhookDoesNotThrow() {
        var notifier = notifier();
        server.stop(0);
        assertThatCode(() -> notifier.letterGenerated(letter(300))).doesNotThrowAnyException();
        assertThat(count("failed")).isGreaterThanOrEqualTo(1);
    }
}

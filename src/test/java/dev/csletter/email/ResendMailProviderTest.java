package dev.csletter.email;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Resend 호스트에 연결하지 않습니다. loopback HTTP 서버로 실제 HTTP 계약만 검증합니다. */
class ResendMailProviderTest {
    HttpServer server;
    ExecutorService executor;
    ResendMailProvider provider;
    AtomicReference<String> body = new AtomicReference<>("{\"id\":\"message-1\"}");
    AtomicReference<Integer> status = new AtomicReference<>(200);
    AtomicReference<String> retryAfter = new AtomicReference<>("123");
    AtomicReference<Map<String, Object>> received = new AtomicReference<>();
    volatile boolean delayed;
    volatile boolean delayedBody;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/emails", exchange -> {
            received.set(Map.of(
                    "method",
                    exchange.getRequestMethod(),
                    "path",
                    exchange.getRequestURI().getPath(),
                    "key",
                    Objects.toString(exchange.getRequestHeaders().getFirst("Idempotency-Key"), ""),
                    "auth",
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    "body",
                    new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
            if (delayed) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            var bytes = body.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Retry-After", retryAfter.get());
            try {
                exchange.sendResponseHeaders(status.get(), bytes.length);
                if (delayedBody) {
                    exchange.getResponseBody().flush();
                    try {
                        Thread.sleep(250);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                exchange.getResponseBody().write(bytes);
            } catch (java.io.IOException ignored) {
            } finally {
                exchange.close();
            }
        });
        server.start();
        provider = new ResendMailProvider(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
                "test-only-key",
                new ObjectMapper(),
                Duration.ofSeconds(2));
    }

    @AfterEach
    void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    @Test
    void sendsJsonAndSameIdempotencyHeader() {
        var result = provider.send("{\"subject\":\"CSLetter\"}", "csletter/delivery-1");
        assertThat(result.kind()).isEqualTo(ProviderResult.Kind.ACCEPTED);
        assertThat(result.messageId()).isEqualTo("message-1");
        assertThat(received.get())
                .containsEntry("method", "POST")
                .containsEntry("path", "/emails")
                .containsEntry("key", "csletter/delivery-1")
                .containsEntry("auth", "Bearer test-only-key");
    }

    @Test
    void retrievesKnownMessageWithoutSending() {
        body.set("{\"id\":\"message-1\",\"last_event\":\"delivered\"}");
        assertThat(provider.lookup("message-1").outcome()).isEqualTo("DELIVERED");
        assertThat(received.get()).containsEntry("method", "GET").containsEntry("path", "/emails/message-1");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 404, 422})
    void validationErrorsArePermanent(int code) {
        status.set(code);
        body.set("{\"name\":\"validation_error\",\"message\":\"not logged\"}");
        assertThat(provider.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.PERMANENT);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403})
    void apiKeyAndDomainErrorsAreRetryable(int code) {
        status.set(code);
        body.set("{\"name\":\"invalid_api_key\",\"message\":\"not logged\"}");
        var result = provider.send("{}", "test");
        assertThat(result.kind()).isEqualTo(ProviderResult.Kind.RETRYABLE);
        assertThat(result.code()).isEqualTo("PROVIDER_ACCESS_DENIED");
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 500, 503})
    void serverErrorsAreUncertainAndRetryOnlyWithSameKey(int code) {
        status.set(code);
        assertThat(provider.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
    }

    @Test
    void rateLimitUsesRetryAfterWithoutSleeping() {
        status.set(429);
        var result = provider.send("{}", "test");
        assertThat(result.kind()).isEqualTo(ProviderResult.Kind.RETRYABLE);
        assertThat(result.retryAfter()).isEqualTo(Duration.ofSeconds(123));
        retryAfter.set("invalid");
        assertThat(provider.send("{}", "test").retryAfter()).isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void conflictsDistinguishPayloadMismatchFromInProgress() {
        status.set(409);
        body.set("{\"name\":\"invalid_idempotent_request\"}");
        assertThat(provider.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.PERMANENT);
        body.set("{\"name\":\"concurrent_idempotent_requests\"}");
        assertThat(provider.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
    }

    @Test
    void malformedSuccessfulResponseDoesNotProveAcceptance() {
        body.set("{}");
        assertThat(provider.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
        body.set("not-json");
        assertThat(provider.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
    }

    @Test
    void timeoutIsUnknown() {
        delayed = true;
        var fast = new ResendMailProvider(
                HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
                "test-only-key",
                new ObjectMapper(),
                Duration.ofMillis(75));
        assertThat(fast.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
    }

    @Test
    void oversizedResponseDoesNotProveAcceptance() {
        body.set("{\"id\":\"message-1\",\"padding\":\"" + "x".repeat(65536) + "\"}");
        assertThat(provider.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
        assertThat(provider.lookup("message-1").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
    }

    @Test
    void timeoutIncludesBodyAfterResponseHeaders() {
        delayedBody = true;
        var fast = new ResendMailProvider(
                HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
                "test-only-key",
                new ObjectMapper(),
                Duration.ofMillis(75));
        assertThat(fast.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
    }

    @Test
    void missingLookupIsInconclusiveAndDoesNotResend() {
        status.set(404);
        assertThat(provider.lookup("message-1").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
        assertThat(provider.lookup("../../emails").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
    }

    @Test
    void interruptionIsPreservedForCaller() {
        Thread.currentThread().interrupt();
        try {
            assertThat(provider.send("{}", "test").kind()).isEqualTo(ProviderResult.Kind.UNKNOWN);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }
}

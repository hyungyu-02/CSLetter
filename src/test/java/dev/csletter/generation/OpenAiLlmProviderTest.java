package dev.csletter.generation;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OpenAiLlmProviderTest {
    HttpServer server;
    ExecutorService executor;
    final ObjectMapper json = new ObjectMapper();
    final AtomicReference<JsonNode> captured = new AtomicReference<>();
    final LlmProvider.Request request = new LlmProvider.Request(
            "WRITER",
            "configured-model",
            "writer-v1",
            "system instructions",
            "external data",
            GenerationJson.schema("WRITER"));

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool(r -> {
            var t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(executor);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    OpenAiLlmProvider provider(Duration timeout) {
        return new OpenAiLlmProvider(
                HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/responses"),
                "test-key-never-live",
                json,
                timeout,
                6000);
    }

    void respond(int status, String body, String retryAfter) {
        server.createContext("/responses", exchange -> {
            captured.set(json.readTree(exchange.getRequestBody()));
            if (retryAfter != null) exchange.getResponseHeaders().set("Retry-After", retryAfter);
            exchange.getResponseHeaders().set("x-request-id", "request_test");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
    }

    String response(String status, String content) {
        return "{\"id\":\"response_test\",\"model\":\"actual-model\",\"status\":\"" + status
                + "\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":" + content
                + "}],\"usage\":{\"input_tokens\":100,\"input_tokens_details\":{\"cached_tokens\":20},\"output_tokens\":50}}";
    }

    @Test
    void responsesContractUsesStrictSchemaAndRecordsActualModelAndUsage() {
        respond(200, response("completed", "[{\"type\":\"output_text\",\"text\":\"{}\"}]"), null);
        var result = provider(Duration.ofSeconds(2)).complete(request);
        assertThat(result.text()).isEqualTo("{}");
        assertThat(result.model()).isEqualTo("actual-model");
        assertThat(result.responseId()).isEqualTo("response_test");
        assertThat(result.requestId()).isEqualTo("request_test");
        assertThat(result.usage().input()).isEqualTo(100);
        assertThat(result.usage().cachedInput()).isEqualTo(20);
        assertThat(result.usage().output()).isEqualTo(50);
        assertThat(captured.get().path("store").asBoolean()).isFalse();
        assertThat(captured.get().path("text").path("format").path("strict").asBoolean())
                .isTrue();
        assertThat(captured.get().path("input").get(0).path("role").asText()).isEqualTo("system");
        assertThat(captured.get().path("model").asText()).isEqualTo("configured-model");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 422})
    void rejectedRequestIsPermanent(int status) {
        respond(status, "private provider error", null);
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .isInstanceOfSatisfying(GenerationFailure.class, f -> {
                    assertThat(f.retryable()).isFalse();
                    assertThat(f.getMessage()).isEqualTo("LLM_REQUEST_REJECTED");
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 500, 502, 503})
    void temporaryFailureIsRetryable(int status) {
        respond(status, "provider failure", null);
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .isInstanceOfSatisfying(
                        GenerationFailure.class, f -> assertThat(f.retryable()).isTrue());
    }

    @Test
    void rateLimitHonorsRetryAfter() {
        respond(429, "{}", "120");
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .isInstanceOfSatisfying(GenerationFailure.class, f -> {
                    assertThat(f.getMessage()).isEqualTo("LLM_RATE_LIMIT");
                    assertThat(f.retryAfter()).isEqualTo(Duration.ofMinutes(2));
                });
    }

    @Test
    void refusalCannotBecomeUsableDraft() {
        respond(200, response("completed", "[{\"type\":\"refusal\",\"refusal\":\"refused\"}]"), null);
        var result = provider(Duration.ofSeconds(2)).complete(request);
        assertThat(result.status()).isEqualTo("refused");
        assertThatThrownBy(() -> GenerationJson.usable(result)).hasMessage("LLM_INCOMPLETE_OR_REFUSED");
    }

    @Test
    void incompleteOutputCannotBePublished() {
        respond(200, response("incomplete", "[{\"type\":\"output_text\",\"text\":\"{}\"}]"), null);
        assertThatThrownBy(() ->
                        GenerationJson.usable(provider(Duration.ofSeconds(2)).complete(request)))
                .hasMessage("LLM_INCOMPLETE_OR_REFUSED");
    }

    @Test
    void multipleOutputTextsAreNotSilentlyJoined() {
        respond(
                200,
                response(
                        "completed",
                        "[{\"type\":\"output_text\",\"text\":\"{}\"},{\"type\":\"output_text\",\"text\":\"{}\"}]"),
                null);
        assertThat(provider(Duration.ofSeconds(2)).complete(request).status()).isEqualTo("invalid_output");
    }

    @Test
    void absentUsageIsUnknownRatherThanZero() {
        respond(
                200,
                "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"output_text\",\"text\":\"{}\"}]}]}",
                null);
        assertThat(provider(Duration.ofSeconds(2)).complete(request).usage().input())
                .isNull();
    }

    @Test
    void oversizedBodyIsStoppedBeforeUnboundedBuffering() {
        respond(200, "x".repeat(1048577), null);
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .hasMessage("LLM_RESPONSE_TOO_LARGE");
    }

    @Test
    void malformedResponseHasSafeCode() {
        respond(200, "private bad JSON body", null);
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .hasMessage("INVALID_LLM_JSON");
    }

    @Test
    void timeoutBeforeHeadersHasSpecificRetryableCode() {
        server.createContext("/responses", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        assertThatThrownBy(() -> provider(Duration.ofMillis(200)).complete(request))
                .isInstanceOfSatisfying(GenerationFailure.class, f -> {
                    assertThat(f.getMessage()).isEqualTo("LLM_TIMEOUT");
                    assertThat(f.retryable()).isTrue();
                });
    }

    @Test
    void timeoutBoundsSlowBodyAfterHeaders() {
        server.createContext("/responses", exchange -> {
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(200, 0);
            try (var out = exchange.getResponseBody()) {
                out.write('{');
                out.flush();
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                out.write('}');
            }
        });
        long start = System.nanoTime();
        assertThatThrownBy(() -> provider(Duration.ofMillis(200)).complete(request))
                .hasMessage("LLM_TIMEOUT");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(900));
    }

    @Test
    void interruptedCallPreservesThreadFlag() throws Exception {
        server.createContext("/responses", exchange -> {
            exchange.getRequestBody().readAllBytes();
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var result = pool.submit(() -> {
                Thread.currentThread().interrupt();
                try {
                    provider(Duration.ofSeconds(2)).complete(request);
                    return false;
                } catch (GenerationFailure failure) {
                    boolean interrupted = Thread.currentThread().isInterrupted();
                    Thread.interrupted();
                    return failure.getMessage().equals("LLM_INTERRUPTED") && interrupted;
                }
            });
            assertThat(result.get(3, TimeUnit.SECONDS)).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "insufficient_quota",
                "credit_balance_exhausted",
                "billing_hard_limit_reached",
                "project_spend_limit_exceeded",
                "organization_spend_limit_exceeded"
            })
    void billingLimitIsNotTreatedAsTransientRateLimit(String code) {
        respond(429, "{\"error\":{\"code\":\"" + code + "\"}}", null);
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .isInstanceOfSatisfying(GenerationFailure.class, f -> {
                    assertThat(f.retryable()).isFalse();
                    assertThat(f.getMessage()).isEqualTo("LLM_BILLING_LIMIT");
                });
    }
    // 2026-12-14~16 운영에서 받은 실제 응답 형태(크레딧 소진)
    @Test
    void creditBalanceExhaustedResponseIsBillingLimit() {
        respond(
                429,
                "{\"error\":{\"message\":\"You have no credits remaining.\",\"type\":\"insufficient_quota\",\"param\":null,\"code\":\"credit_balance_exhausted\"}}",
                null);
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .isInstanceOfSatisfying(GenerationFailure.class, f -> {
                    assertThat(f.retryable()).isFalse();
                    assertThat(f.getMessage()).isEqualTo("LLM_BILLING_LIMIT");
                });
    }
    // code가 새 값으로 바뀌어도 type이 insufficient_quota면 결제 한도로 봅니다.
    @Test
    void unknownCodeWithInsufficientQuotaTypeIsBillingLimit() {
        respond(429, "{\"error\":{\"type\":\"insufficient_quota\",\"code\":\"some_future_code\"}}", null);
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .hasMessage("LLM_BILLING_LIMIT");
    }

    @Test
    void ordinaryRateLimitCodeStaysRetryable() {
        respond(429, "{\"error\":{\"type\":\"requests\",\"code\":\"rate_limit_exceeded\"}}", "30");
        assertThatThrownBy(() -> provider(Duration.ofSeconds(2)).complete(request))
                .isInstanceOfSatisfying(GenerationFailure.class, f -> {
                    assertThat(f.retryable()).isTrue();
                    assertThat(f.getMessage()).isEqualTo("LLM_RATE_LIMIT");
                    assertThat(f.retryAfter()).isEqualTo(Duration.ofSeconds(30));
                });
    }

    @Test
    void stopGuardRunsBeforeAnyHttpRequest() {
        respond(200, "{}", null);
        var adapter = new OpenAiLlmProvider(
                HttpClient.newHttpClient(),
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/responses"),
                "test",
                json,
                Duration.ofSeconds(2),
                6000,
                () -> {
                    throw new GenerationFailure("LLM_CALLS_STOPPED", false);
                });
        assertThatThrownBy(() -> adapter.complete(request)).hasMessage("LLM_CALLS_STOPPED");
        assertThat(captured.get()).isNull();
    }

    @Test
    void researchRequiresBoundedWebSearchAndPreservesProviderCitationMetadata() {
        respond(
                200,
                """
            {"status":"completed","output":[
              {"type":"web_search_call","status":"completed","action":{"type":"search","sources":[{"url":"https://man7.org/linux/man-pages/man7/pthreads.7.html"}]}},
              {"type":"web_search_call","status":"completed","action":{"type":"open_page","url":"https://man7.org/linux/man-pages/man7/pthreads.7.html"}},
              {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Research with citations","annotations":[{"type":"url_citation","url":"https://man7.org/linux/man-pages/man7/pthreads.7.html","title":"pthreads(7)","start_index":0,"end_index":8}]}]}
            ],"usage":{"input_tokens":100,"output_tokens":50}}
            """,
                null);
        var research = new LlmProvider.Request(
                "RESEARCHER",
                "explicit-model",
                "researcher-v1",
                "system",
                "question",
                null,
                new LlmProvider.WebSearchOptions(3, 2));
        var result = provider(Duration.ofMillis(10)).complete(research);
        assertThat(captured.get().path("tools").get(0).path("type").asText()).isEqualTo("web_search");
        assertThat(captured.get()
                        .path("tools")
                        .get(0)
                        .path("filters")
                        .path("allowed_domains")
                        .toString())
                .contains("man7.org");
        assertThat(captured.get()
                        .path("tools")
                        .get(0)
                        .path("external_web_access")
                        .asBoolean())
                .isTrue();
        assertThat(captured.get().path("tool_choice").asText()).isEqualTo("required");
        assertThat(captured.get().path("max_tool_calls").asInt()).isEqualTo(3);
        assertThat(captured.get().path("text").path("format").path("type").asText())
                .isEqualTo("text");
        assertThat(captured.get().path("include").toString()).contains("web_search_call.action.sources");
        assertThat(result.webEvidence().completedCalls()).isEqualTo(2);
        assertThat(result.webEvidence().citations())
                .containsExactly(new LlmProvider.Citation(
                        "https://man7.org/linux/man-pages/man7/pthreads.7.html", "pthreads(7)", 0, 8));
        assertThat(result.webEvidence().consultedUrls())
                .containsExactly("https://man7.org/linux/man-pages/man7/pthreads.7.html");
    }

    @Test
    void writerCallsDoNotEnableWebTools() {
        respond(200, response("completed", "[{\"type\":\"output_text\",\"text\":\"{}\"}]"), null);
        assertThat(provider(Duration.ofSeconds(2)).complete(request).webEvidence())
                .isNull();
        assertThat(captured.get().has("tools")).isFalse();
    }

    @Test
    void failedWebCallsAndLinksInTextAreNotEvidence() {
        respond(
                200,
                """
            {"status":"completed","output":[{"type":"web_search_call","status":"failed"},
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"https://man7.org/"}]}]}
            """,
                null);
        var research = new LlmProvider.Request(
                "RESEARCHER",
                "explicit-model",
                "researcher-v1",
                "system",
                "question",
                null,
                new LlmProvider.WebSearchOptions(1, 2));
        var evidence = provider(Duration.ofSeconds(2)).complete(research).webEvidence();
        assertThat(evidence.completedCalls()).isZero();
        assertThat(evidence.citations()).isEmpty();
    }

    @Test
    void researchUsesFinalMessageRatherThanMixingProgressTextAndCitationOffsets() {
        respond(
                200,
                """
            {"status":"completed","output":[
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Searching now"}]},
            {"type":"web_search_call","status":"completed","action":{"type":"search"}},
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"Final research","annotations":[{"type":"url_citation","url":"https://man7.org/","title":"Linux","start_index":0,"end_index":5}]}]}]}
            """,
                null);
        var research = new LlmProvider.Request(
                "RESEARCHER",
                "model",
                "researcher-v1",
                "system",
                "question",
                null,
                new LlmProvider.WebSearchOptions(1, 2));
        var result = provider(Duration.ofSeconds(2)).complete(research);
        assertThat(result.status()).isEqualTo("completed");
        assertThat(result.text()).isEqualTo("Final research");
        assertThat(result.webEvidence().citations().getFirst().startIndex()).isZero();
    }
}

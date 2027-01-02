package dev.csletter.generation;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.common.BoundedBody;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

public class OpenAiLlmProvider implements LlmProvider {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OpenAiLlmProvider.class);
    /** type이 빠진 응답에 대비한 code 목록. credit_balance_exhausted는 2026-12-14에 실제로 받은 값입니다. */
    static final Set<String> BILLING_CODES = Set.of(
            "insufficient_quota",
            "credit_balance_exhausted",
            "billing_hard_limit_reached",
            "organization_spend_limit_exceeded",
            "project_spend_limit_exceeded");

    private final HttpClient client;
    private final URI endpoint;
    private final String apiKey;
    private final ObjectMapper json;
    private final Duration timeout;
    private final int maxOutput;
    private final Consumer<Request> beforeCall;

    public OpenAiLlmProvider(
            HttpClient client, URI endpoint, String apiKey, ObjectMapper json, Duration timeout, int maxOutput) {
        this(client, endpoint, apiKey, json, timeout, maxOutput, () -> {});
    }

    public OpenAiLlmProvider(
            HttpClient client,
            URI endpoint,
            String apiKey,
            ObjectMapper json,
            Duration timeout,
            int maxOutput,
            Runnable beforeCall) {
        this(client, endpoint, apiKey, json, timeout, maxOutput, request -> beforeCall.run());
    }

    public OpenAiLlmProvider(
            HttpClient client,
            URI endpoint,
            String apiKey,
            ObjectMapper json,
            Duration timeout,
            int maxOutput,
            Consumer<Request> beforeCall) {
        this.client = client;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.json = json;
        this.timeout = timeout;
        this.maxOutput = maxOutput;
        this.beforeCall = beforeCall;
    }

    @Override
    public String name() {
        return "openai";
    }

    @Override
    public Response complete(Request request) {
        beforeCall.accept(request);
        try {
            var body = new LinkedHashMap<String, Object>(Map.of(
                    "model",
                    request.model(),
                    "store",
                    false,
                    "max_output_tokens",
                    maxOutput,
                    "input",
                    List.of(
                            Map.of("role", "system", "content", request.system()),
                            Map.of("role", "user", "content", request.input())),
                    "text",
                    request.webSearch() == null
                            ? Map.of(
                                    "format",
                                    Map.of(
                                            "type",
                                            "json_schema",
                                            "name",
                                            request.role().toLowerCase(),
                                            "strict",
                                            true,
                                            "schema",
                                            request.schema()))
                            : Map.of("format", Map.of("type", "text"))));
            Duration callTimeout = timeout;
            if (request.webSearch() != null) {
                body.put(
                        "tools",
                        List.of(Map.of(
                                "type",
                                "web_search",
                                "external_web_access",
                                true,
                                "filters",
                                Map.of("allowed_domains", SourcePolicy.DOMAINS))));
                body.put("tool_choice", "required");
                body.put("max_tool_calls", request.webSearch().maxToolCalls());
                body.put("include", List.of("web_search_call.action.sources"));
                callTimeout = Duration.ofSeconds(request.webSearch().timeoutSeconds());
            }
            var http = HttpRequest.newBuilder(endpoint)
                    .timeout(callTimeout)
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                    .build();
            var future = client.sendAsync(
                    http,
                    info -> new BoundedBody(1048576, () -> new GenerationFailure("LLM_RESPONSE_TOO_LARGE", true)));
            HttpResponse<byte[]> result;
            try {
                result = future.get(callTimeout.toMillis(), TimeUnit.MILLISECONDS);
            } catch (TimeoutException exception) {
                future.cancel(true);
                throw new GenerationFailure("LLM_TIMEOUT", true);
            } catch (InterruptedException exception) {
                future.cancel(true);
                throw exception;
            } catch (ExecutionException exception) {
                if (exception.getCause() instanceof java.net.http.HttpTimeoutException)
                    throw new GenerationFailure("LLM_TIMEOUT", true);
                if (exception.getCause() instanceof GenerationFailure failure) throw failure;
                throw exception;
            }
            {
                byte[] bytes = result.body();
                int status = result.statusCode();
                if (status == 429) {
                    String code = "", type = "";
                    try {
                        var error = json.readTree(bytes).path("error");
                        code = error.path("code").asText();
                        type = error.path("type").asText();
                    } catch (Exception ignored) {
                    }
                    // OpenAI는 크레딧·지출 한도 소진도 429로 보냅니다. code는 바뀌어 왔으므로(예: credit_balance_exhausted)
                    // 분류 기준인 type=insufficient_quota도 함께 봅니다. 재시도해도 풀리지 않으므로 재시도하지 않습니다.
                    boolean billing = type.equals("insufficient_quota") || BILLING_CODES.contains(code);
                    log.warn(
                            "OpenAI 429 role={} type={} code={} classified={}",
                            request.role(),
                            safe(type),
                            safe(code),
                            billing ? "LLM_BILLING_LIMIT" : "LLM_RATE_LIMIT");
                    if (billing) throw new GenerationFailure("LLM_BILLING_LIMIT", false);
                    long seconds = 60;
                    try {
                        seconds = Long.parseLong(
                                result.headers().firstValue("Retry-After").orElse("60"));
                    } catch (NumberFormatException ignored) {
                    }
                    throw new GenerationFailure(
                            "LLM_RATE_LIMIT", true, Duration.ofSeconds(Math.max(1, Math.min(86400, seconds))));
                }
                if (status == 408 || status >= 500) throw new GenerationFailure("LLM_TEMPORARY_ERROR", true);
                if (status < 200 || status >= 300) throw new GenerationFailure("LLM_REQUEST_REJECTED", false);
                var response = GenerationJson.providerResponse(new String(bytes, StandardCharsets.UTF_8));
                String responseStatus = response.path("status").asText();
                StringBuilder text = new StringBuilder();
                int outputs = 0, completedWebCalls = 0;
                var citations = new ArrayList<Citation>();
                var consultedUrls = new LinkedHashSet<String>();
                for (var item : response.path("output")) {
                    if (item.path("type").asText().equals("web_search_call")
                            && item.path("status").asText().equals("completed")) {
                        completedWebCalls++;
                        var action = item.path("action");
                        if (action.path("url").isTextual())
                            consultedUrls.add(action.path("url").asText());
                        for (var source : action.path("sources"))
                            if (source.path("url").isTextual())
                                consultedUrls.add(source.path("url").asText());
                    }
                    if (!item.path("type").asText().equals("message")
                            || !item.path("role").asText().equals("assistant")) continue;
                    // 조사 중 진행 메시지가 있어도 마지막 assistant 결과와 그 인용 위치만 사용합니다.
                    if (request.webSearch() != null) {
                        text.setLength(0);
                        citations.clear();
                        outputs = 0;
                    }
                    for (var content : item.path("content")) {
                        if (content.path("type").asText().equals("refusal")) responseStatus = "refused";
                        if (content.path("type").asText().equals("output_text")) {
                            text.append(content.path("text").asText());
                            outputs++;
                            for (var annotation : content.path("annotations")) {
                                if (annotation.path("type").asText().equals("url_citation")
                                        && annotation.path("url").isTextual()
                                        && annotation.path("title").isTextual())
                                    citations.add(new Citation(
                                            annotation.path("url").asText(),
                                            annotation.path("title").asText(),
                                            index(annotation.path("start_index")),
                                            index(annotation.path("end_index"))));
                            }
                        }
                    }
                }
                if (outputs != 1 && !responseStatus.equals("refused")) responseStatus = "invalid_output";
                var usage = response.path("usage");
                return new Response(
                        text.toString(),
                        safe(response.path("model").asText(), 128),
                        safe(response.path("id").asText(), 200),
                        safe(result.headers().firstValue("x-request-id").orElse(""), 200),
                        new Usage(
                                number(usage.path("input_tokens")),
                                number(usage.path("input_tokens_details").path("cached_tokens")),
                                number(usage.path("output_tokens"))),
                        responseStatus,
                        request.webSearch() == null
                                ? null
                                : new WebEvidence(completedWebCalls, citations, List.copyOf(consultedUrls)));
            }
        } catch (GenerationFailure exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new GenerationFailure("LLM_INTERRUPTED", true);
        } catch (Exception exception) {
            throw new GenerationFailure("LLM_NETWORK_OR_RESPONSE_ERROR", true);
        }
    }

    private Long number(com.fasterxml.jackson.databind.JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() && node.asLong() >= 0 ? node.asLong() : null;
    }

    private Integer index(com.fasterxml.jackson.databind.JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToInt() && node.asInt() >= 0 ? node.asInt() : null;
    }
    /** 로그용 오류 식별자: 영문·숫자·밑줄만 64자까지. */
    private static String safe(String value) {
        String kept = value.replaceAll("[^A-Za-z0-9_.-]", "");
        return kept.substring(0, Math.min(64, kept.length()));
    }

    private String safe(String value, int limit) {
        return value == null
                ? null
                : value.substring(0, Math.min(limit, value.length())).replaceAll("[\\r\\n]", "");
    }
}

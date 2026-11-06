package dev.csletter.generation;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.common.BoundedBody;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

public class OpenAiLlmProvider implements LlmProvider {
    private final HttpClient client;
    private final URI endpoint;
    private final String apiKey;
    private final ObjectMapper json;
    private final Duration timeout;
    private final int maxOutput;
    private final Runnable beforeCall;
    public OpenAiLlmProvider(HttpClient client, URI endpoint, String apiKey, ObjectMapper json, Duration timeout, int maxOutput) {
        this(client,endpoint,apiKey,json,timeout,maxOutput,()->{});
    }
    public OpenAiLlmProvider(HttpClient client, URI endpoint, String apiKey, ObjectMapper json, Duration timeout, int maxOutput, Runnable beforeCall) {
        this.client = client; this.endpoint = endpoint; this.apiKey = apiKey; this.json = json; this.timeout = timeout; this.maxOutput = maxOutput;
        this.beforeCall=beforeCall;
    }
    @Override public String name() { return "openai"; }
    @Override public Response complete(Request request) {
        beforeCall.run();
        try {
            var body = Map.of("model", request.model(), "store", false, "max_output_tokens", maxOutput,
                    "input", List.of(Map.of("role", "system", "content", request.system()), Map.of("role", "user", "content", request.input())),
                    "text", Map.of("format", Map.of("type", "json_schema", "name", request.role().toLowerCase(), "strict", true, "schema", request.schema())));
            var http = HttpRequest.newBuilder(endpoint).timeout(timeout).header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
            var future = client.sendAsync(http, info -> new BoundedBody(1048576, () -> new GenerationFailure("LLM_RESPONSE_TOO_LARGE",true)));
            HttpResponse<byte[]> result;
            try { result = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS); }
            catch (TimeoutException exception) { future.cancel(true); throw new GenerationFailure("LLM_TIMEOUT",true); }
            catch (InterruptedException exception) { future.cancel(true); throw exception; }
            catch (ExecutionException exception) {
                if (exception.getCause() instanceof java.net.http.HttpTimeoutException) throw new GenerationFailure("LLM_TIMEOUT",true);
                if (exception.getCause() instanceof GenerationFailure failure) throw failure;
                throw exception;
            }
            {
                byte[] bytes = result.body();
                int status = result.statusCode();
                if (status == 429) {
                    String code="";
                    try { code=json.readTree(bytes).path("error").path("code").asText(); } catch(Exception ignored) { }
                    if(Set.of("insufficient_quota","organization_spend_limit_exceeded","project_spend_limit_exceeded").contains(code))
                        throw new GenerationFailure("LLM_BILLING_LIMIT",false);
                    long seconds = 60;
                    try { seconds = Long.parseLong(result.headers().firstValue("Retry-After").orElse("60")); } catch (NumberFormatException ignored) { }
                    throw new GenerationFailure("LLM_RATE_LIMIT", true, Duration.ofSeconds(Math.max(1, Math.min(86400, seconds))));
                }
                if (status == 408 || status >= 500) throw new GenerationFailure("LLM_TEMPORARY_ERROR", true);
                if (status < 200 || status >= 300) throw new GenerationFailure("LLM_REQUEST_REJECTED", false);
                var response = GenerationJson.parse(new String(bytes, StandardCharsets.UTF_8));
                String responseStatus = response.path("status").asText();
                StringBuilder text = new StringBuilder(); int outputs = 0;
                for (var item : response.path("output")) {
                    if (!item.path("type").asText().equals("message") || !item.path("role").asText().equals("assistant")) continue;
                    for (var content : item.path("content")) {
                        if (content.path("type").asText().equals("refusal")) responseStatus = "refused";
                        if (content.path("type").asText().equals("output_text")) { text.append(content.path("text").asText()); outputs++; }
                    }
                }
                if (outputs != 1 && !responseStatus.equals("refused")) responseStatus = "invalid_output";
                var usage = response.path("usage");
                return new Response(text.toString(), safe(response.path("model").asText(), 128), safe(response.path("id").asText(), 200),
                        safe(result.headers().firstValue("x-request-id").orElse(""), 200),
                        new Usage(number(usage.path("input_tokens")), number(usage.path("input_tokens_details").path("cached_tokens")), number(usage.path("output_tokens"))), responseStatus);
            }
        } catch (GenerationFailure exception) { throw exception; }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new GenerationFailure("LLM_INTERRUPTED", true); }
        catch (Exception exception) { throw new GenerationFailure("LLM_NETWORK_OR_RESPONSE_ERROR", true); }
    }
    private Long number(com.fasterxml.jackson.databind.JsonNode node) { return node.isIntegralNumber() && node.canConvertToLong() && node.asLong() >= 0 ? node.asLong() : null; }
    private String safe(String value, int limit) { return value == null ? null : value.substring(0, Math.min(limit, value.length())).replaceAll("[\\r\\n]", ""); }
}

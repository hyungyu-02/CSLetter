package dev.csletter.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.common.BoundedBody;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.concurrent.TimeUnit;

/** 자동 HTTP 재시도 대신 애플리케이션의 고정 payload/key 정책으로만 재시도합니다. */
public class ResendMailProvider implements LetterMailProvider {
    private final HttpClient client;
    private final URI baseUrl;
    private final String apiKey;
    private final ObjectMapper json;
    private final Duration timeout;

    public ResendMailProvider(HttpClient client, URI baseUrl, String apiKey, ObjectMapper json, Duration timeout) {
        this.client = client;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
        this.json = json;
        this.timeout = timeout;
    }

    @Override
    public String name() {
        return "resend";
    }

    @Override
    public boolean supportsIdempotency() {
        return true;
    }

    @Override
    public ProviderResult send(String payload, String key) {
        var request = request("emails")
                .header("Idempotency-Key", key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        return execute(request, false);
    }

    @Override
    public ProviderResult lookup(String messageId) {
        if (!messageId.matches("[a-zA-Z0-9_-]{1,200}"))
            return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "INVALID_MESSAGE_ID");
        return execute(request("emails/" + messageId).GET().build(), true);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(baseUrl.resolve(path))
                .timeout(timeout)
                .header("Authorization", "Bearer " + apiKey)
                .header("Accept", "application/json");
    }

    private ProviderResult execute(HttpRequest request, boolean lookup) {
        try {
            var future = client.sendAsync(
                    request,
                    info -> new BoundedBody(65536, () -> new IllegalStateException("Provider response too large")));
            HttpResponse<byte[]> response;
            // 헤더뿐 아니라 본문 수신 완료까지 기한을 적용하고 미완료 요청을 취소합니다.
            try {
                response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                if (!future.isDone()) future.cancel(true);
            }
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                var body = json.readTree(response.body());
                String id = body.path("id").asText();
                if (!id.matches("[a-zA-Z0-9_-]{1,200}"))
                    return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "INVALID_PROVIDER_RESPONSE");
                String outcome = lookup ? outcome(body.path("last_event").asText()) : "NONE";
                return new ProviderResult(ProviderResult.Kind.ACCEPTED, "ACCEPTED", id, Duration.ZERO, outcome);
            }
            String error = "";
            try {
                error = json.readTree(response.body()).path("name").asText();
            } catch (Exception ignored) {
            }
            if (status == 429) {
                long seconds = 60;
                try {
                    seconds = Math.max(
                            1,
                            Long.parseLong(
                                    response.headers().firstValue("Retry-After").orElse("60")));
                } catch (NumberFormatException ignored) {
                }
                return new ProviderResult(
                        ProviderResult.Kind.RETRYABLE,
                        "RATE_LIMITED",
                        null,
                        Duration.ofSeconds(Math.min(seconds, 86400)),
                        "NONE");
            }
            if (lookup) return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "LOOKUP_INCONCLUSIVE");
            if (status == 409 && error.equals("concurrent_idempotent_requests"))
                return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "PROVIDER_IN_PROGRESS");
            if (status == 408 || status >= 500)
                return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "PROVIDER_UNAVAILABLE");
            // API 키·발신 도메인 문제입니다. 발송되지 않은 것이 확실하고 운영자가 고치면 풀리므로 다시 시도합니다.
            if (status == 401 || status == 403)
                return ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "PROVIDER_ACCESS_DENIED");
            return ProviderResult.failure(
                    ProviderResult.Kind.PERMANENT, status == 409 ? "PAYLOAD_CONFLICT" : "PROVIDER_REJECTED");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "REQUEST_INTERRUPTED");
        } catch (Exception exception) {
            // Timeout・응답 파싱 오류는 접수되지 않았다는 증거가 아닙니다. 본문・주소는 로그하지 않습니다.
            return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "NETWORK_OR_RESPONSE_ERROR");
        }
    }

    private String outcome(String event) {
        return switch (event) {
            case "delivered" -> "DELIVERED";
            case "delivery_delayed" -> "DELAYED";
            case "bounced" -> "BOUNCED";
            case "complained" -> "COMPLAINED";
            case "failed" -> "FAILED";
            case "suppressed" -> "SUPPRESSED";
            default -> "NONE";
        };
    }
}

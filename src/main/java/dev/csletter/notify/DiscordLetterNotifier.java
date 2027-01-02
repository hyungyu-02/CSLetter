package dev.csletter.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.common.BoundedBody;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.slf4j.*;

/**
 * 레터 생성 성공 시 Discord 웹훅으로 제목과 본문 전체를 보냅니다.
 *
 * <p>알림은 부가 기능이라 실패해도 예외를 던지지 않고, 결과는 로그(코드만)와
 * {@code csletter_notify_discord_messages_total{result}} 카운터로 남깁니다. 웹훅 URL은 로그에 쓰지 않습니다.
 * 429는 Discord가 알려준 대기 시간(최대 {@code maxRetryWait})만큼 기다려 한 번 다시 보냅니다.
 */
public class DiscordLetterNotifier implements LetterNotifier {
    private static final Logger log = LoggerFactory.getLogger(DiscordLetterNotifier.class);
    private final HttpClient client;
    private final URI webhook;
    private final ObjectMapper json;
    private final Duration timeout;
    private final Duration maxRetryWait;
    private final Counter sent;
    private final Counter failed;

    public DiscordLetterNotifier(
            HttpClient client,
            URI webhook,
            ObjectMapper json,
            Duration timeout,
            Duration maxRetryWait,
            MeterRegistry registry) {
        this.client = client;
        this.webhook = webhook;
        this.json = json;
        this.timeout = timeout;
        this.maxRetryWait = maxRetryWait;
        this.sent = Counter.builder("csletter.notify.discord.messages")
                .tag("result", "sent")
                .description("Discord letter notification messages")
                .register(registry);
        this.failed = Counter.builder("csletter.notify.discord.messages")
                .tag("result", "failed")
                .description("Discord letter notification messages")
                .register(registry);
    }

    @Override
    public void letterGenerated(GeneratedLetter letter) {
        try {
            var messages = DiscordLetterMessages.build(letter, json);
            for (int i = 0; i < messages.size(); i++) {
                String outcome = post(json.writeValueAsString(messages.get(i)));
                if (!outcome.equals("OK")) {
                    failed.increment(messages.size() - i);
                    log.warn("Discord letter notification failed code={} part={}/{}", outcome, i + 1, messages.size());
                    return;
                }
                sent.increment();
            }
            log.info("Discord letter notification sent topic={} parts={}", letter.sortOrder(), messages.size());
        } catch (Exception failure) {
            failed.increment();
            log.warn(
                    "Discord letter notification failed code={}",
                    failure.getClass().getSimpleName());
        }
    }

    private String post(String payload) throws Exception {
        for (int attempt = 0; ; attempt++) {
            var request = HttpRequest.newBuilder(webhook)
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();
            var future = client.sendAsync(
                    request,
                    info -> new BoundedBody(65536, () -> new IllegalStateException("Discord response too large")));
            HttpResponse<byte[]> response;
            try {
                response = future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } finally {
                if (!future.isDone()) future.cancel(true);
            }
            int status = response.statusCode();
            if (status >= 200 && status < 300) return "OK";
            if (status == 429 && attempt == 0) {
                Thread.sleep(retryWait(response).toMillis());
                continue;
            }
            return "HTTP_" + status;
        }
    }

    private Duration retryWait(HttpResponse<byte[]> response) {
        double seconds = 1;
        try {
            seconds = json.readTree(response.body()).path("retry_after").asDouble(1);
        } catch (Exception ignored) {
        }
        long millis = (long) Math.ceil(Math.max(0, seconds) * 1000);
        return Duration.ofMillis(Math.min(millis, maxRetryWait.toMillis()));
    }
}

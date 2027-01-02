package dev.csletter.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.email.*;
import java.time.Clock;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** 검증된 Resend adapter를 재사용하되 학습 Delivery·원문 인증 토큰을 DB에 저장하지 않습니다. */
@Component
@Profile("!local")
@ConditionalOnProperty(name = "csletter.email.provider", havingValue = "resend")
public class ResendAuthMailSender implements AuthMailSender {
    private final LetterMailProvider provider;
    private final AuthMailStore store;
    private final MailProviderLimits limits;
    private final ObjectMapper json;
    private final Clock clock;
    private final String from;
    private final String replyTo;
    private final AuthEmailRenderer renderer;

    public ResendAuthMailSender(
            LetterMailProvider provider,
            AuthMailStore store,
            MailProviderLimits limits,
            ObjectMapper json,
            Clock clock,
            @Value("${csletter.auth.from:CSLetter <login@csletter.hyungyu.dev>}") String from,
            @Value("${csletter.email.reply-to:}") String replyTo,
            AuthEmailRenderer renderer) {
        this.provider = provider;
        this.store = store;
        this.limits = limits;
        this.json = json;
        this.clock = clock;
        this.from = from;
        this.replyTo = replyTo;
        this.renderer = renderer;
    }

    @Override
    public void send(String email, String magicLink) {
        int fragment = magicLink.indexOf("#token=");
        if (fragment < 0) throw new IllegalArgumentException("Invalid authentication link");
        var request = store.begin(email, TokenSecrets.hash(magicLink.substring(fragment + 7)));
        if (request.isEmpty()) return; // 차단/계정 존재 여부를 응답으로 구분하지 않습니다.
        UUID id = request.get();
        String messageId = null;
        try {
            if (!limits.awaitReserved("resend", clock.instant()))
                throw new IllegalStateException("Auth mail temporarily unavailable");
            var payload = new LinkedHashMap<String, Object>();
            payload.put("from", from);
            payload.put("to", List.of(email));
            payload.put("subject", "[CSLetter] 로그인 링크");
            payload.put("text", renderer.text(magicLink));
            payload.put("html", renderer.html(magicLink));
            if (!replyTo.isBlank()) payload.put("reply_to", replyTo);
            payload.put("tags", List.of(Map.of("name", "csletter_auth", "value", id.toString())));
            var result = provider.send(json.writeValueAsString(payload), "csletter-auth/" + id);
            if (result.kind() != ProviderResult.Kind.ACCEPTED) throw new IllegalStateException("Auth mail unavailable");
            messageId = result.messageId();
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("Auth mail unavailable");
        } finally {
            store.finish(id, messageId);
        }
        // 태그 없는 Webhook이 HTTP 응답보다 먼저 왔다면 Message ID 연결 후 다시 적용합니다.
        // finish 트랜잭션을 끝낸 뒤 처리하여 인증 발송 행 → 사용자 행의 역순 잠금을 피합니다.
        store.event(messageId, id);
        // 실패·Timeout 시 원문을 보관해 재전송하지 않습니다. 사용자가 새 링크를 요청합니다.
    }
}

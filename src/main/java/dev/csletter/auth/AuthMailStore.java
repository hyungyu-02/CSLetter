package dev.csletter.auth;

import dev.csletter.email.RecipientPolicy;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthMailStore {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final RecipientPolicy recipients;
    public AuthMailStore(JdbcTemplate jdbc, Clock clock, RecipientPolicy recipients) { this.jdbc=jdbc; this.clock=clock; this.recipients=recipients; }
    @Transactional
    public Optional<UUID> begin(String email,String tokenHash) {
        // 토큰 발급/소비/탈퇴와 같은 이메일 단위 직렬화입니다.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", email);
        if(tokenHash==null || jdbc.queryForObject("SELECT count(*) FROM auth_tokens WHERE token_hash=? AND email=? AND consumed_at IS NULL AND expires_at>? AND privacy_version=?",
                Integer.class,tokenHash,email,Timestamp.from(clock.instant()),PrivacyNotice.VERSION)==0) return Optional.empty();
        if (recipients.blocked(email)) return Optional.empty();
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO auth_mail_requests(id,recipient_hash,created_at) VALUES(?,?,?)", id, RecipientPolicy.hash(email), Timestamp.from(clock.instant()));
        return Optional.of(id);
    }
    @Transactional
    public void finish(UUID id, String messageId) {
        jdbc.update("UPDATE auth_mail_requests SET provider_message_id=?,finished_at=? WHERE id=?", messageId, Timestamp.from(clock.instant()), id);
    }
    @Transactional
    public void event(String messageId, UUID correlation) {
        var events=jdbc.queryForList("SELECT * FROM email_provider_events WHERE provider='resend' AND message_id=? AND processed_at IS NULL ORDER BY event_at,event_id FOR UPDATE",messageId);
        if(events.isEmpty()) return;
        var hashes=jdbc.queryForList("SELECT recipient_hash FROM auth_mail_requests WHERE provider_message_id=? OR (id=? AND (provider_message_id IS NULL OR provider_message_id=?))",
                String.class,messageId,correlation,messageId);
        if(hashes.isEmpty()) return;
        // 동시에 도착한 Delivered가 이전 Bounce를 누락시키지 않도록 각 저장 이벤트를 적용합니다.
        for(var event:events) {
            String reason=switch((String)event.get("event_type")) {
                case "email.bounced" -> Boolean.TRUE.equals(event.get("hard_bounce")) ? "BOUNCED" : null;
                case "email.complained" -> "COMPLAINED";
                case "email.suppressed" -> "SUPPRESSED";
                default -> null;
            };
            if(reason!=null) for(String hash:hashes) recipients.suppressHash(hash,reason);
            jdbc.update("UPDATE email_provider_events SET processed_at=? WHERE provider='resend' AND event_id=?",Timestamp.from(clock.instant()),event.get("event_id"));
        }
    }
}

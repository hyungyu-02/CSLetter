package dev.csletter.user;

import dev.csletter.email.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountDeletionService {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AccountDeletionService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public void delete(UUID userId) {
        var emails = jdbc.queryForList("SELECT email FROM users WHERE id=?", String.class, userId);
        if (emails.isEmpty()) return;
        String email = emails.getFirst(), hash = RecipientPolicy.hash(email);
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", email);
        if (jdbc.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE", userId)
                .isEmpty()) return;
        Instant now = clock.instant();
        if (jdbc.queryForObject(
                                """
            SELECT count(*) FROM delivery_dispatches x JOIN letter_deliveries d ON d.id=x.delivery_id
            WHERE d.user_id=? AND x.lease_token IS NOT NULL AND x.started_at>?
            """,
                                Integer.class,
                                userId,
                                Timestamp.from(now.minus(Duration.ofMinutes(5))))
                        > 0
                || jdbc.queryForObject(
                                "SELECT count(*) FROM auth_mail_requests WHERE recipient_hash=? AND finished_at IS NULL AND created_at>?",
                                Integer.class,
                                hash,
                                Timestamp.from(now.minusSeconds(30)))
                        > 0) {
            throw new EmailProblem(409, "ACCOUNT_BUSY");
        }
        // FK 순서대로 삭제합니다. 콘텐츠와 다른 회원의 진도는 건드리지 않습니다.
        jdbc.update("DELETE FROM scheduled_delivery_targets WHERE user_id=?", userId);
        jdbc.update(
                """
            DELETE FROM email_provider_events WHERE delivery_id IN (SELECT id FROM letter_deliveries WHERE user_id=?)
                OR correlation_id IN (SELECT id FROM letter_deliveries WHERE user_id=?)
                OR message_id IN (SELECT provider_message_id FROM auth_mail_requests WHERE recipient_hash=?)
                OR message_id IN (SELECT provider_message_id FROM delivery_dispatches WHERE delivery_id IN (SELECT id FROM letter_deliveries WHERE user_id=?))
            """,
                userId,
                userId,
                hash,
                userId);
        jdbc.update(
                "DELETE FROM delivery_dispatches WHERE delivery_id IN (SELECT id FROM letter_deliveries WHERE user_id=?)",
                userId);
        jdbc.update("DELETE FROM letter_deliveries WHERE user_id=?", userId);
        jdbc.update(
                "DELETE FROM subscription_schedules WHERE subscription_id IN (SELECT id FROM subscriptions WHERE user_id=?)",
                userId);
        jdbc.update("DELETE FROM subscriptions WHERE user_id=?", userId);
        jdbc.update("DELETE FROM development_mail_users WHERE user_id=?", userId);
        jdbc.update("DELETE FROM email_suppressions WHERE user_id=?", userId);
        jdbc.update("DELETE FROM auth_mail_requests WHERE recipient_hash=?", hash);
        jdbc.update("DELETE FROM auth_tokens WHERE email=?", email);
        jdbc.update("UPDATE admin_audit_log SET target_id=NULL WHERE target_id=?", userId);
        jdbc.update("DELETE FROM users WHERE id=?", userId);
        // recipient_suppressions의 90일 지문 외에 계정/수신/인증 데이터는 남기지 않습니다.
    }
}

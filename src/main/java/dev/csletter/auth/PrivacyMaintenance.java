package dev.csletter.auth;

import java.sql.Timestamp;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PrivacyMaintenance {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public PrivacyMaintenance(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }
    // 정리 항목은 서로 독립적입니다. 여러 테이블의 잠금을 끝까지 묶어 탈퇴와 교착하지 않게 합니다.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @Scheduled(initialDelay = 3600000, fixedDelay = 3600000)
    public void clean() {
        Instant now = clock.instant();
        jdbc.update("DELETE FROM auth_tokens WHERE expires_at<=?", Timestamp.from(now));
        jdbc.update(
                "DELETE FROM auth_rate_limits WHERE window_started_at<?",
                Timestamp.from(now.minus(Duration.ofDays(1))));
        jdbc.update(
                "DELETE FROM auth_mail_requests WHERE created_at<?", Timestamp.from(now.minus(Duration.ofDays(30))));
        jdbc.update("DELETE FROM recipient_suppressions WHERE expires_at<=?", Timestamp.from(now));
        jdbc.update(
                "DELETE FROM email_provider_events WHERE event_at<?", Timestamp.from(now.minus(Duration.ofDays(30))));
        jdbc.update("DELETE FROM admin_audit_log WHERE created_at<?", Timestamp.from(now.minus(Duration.ofDays(365))));
        jdbc.update(
                """
            UPDATE delivery_dispatches SET payload='{}'::jsonb WHERE first_attempt_at<? AND payload<>'{}'::jsonb
            AND delivery_id IN (SELECT id FROM letter_deliveries WHERE status='SENT')
            """,
                Timestamp.from(now.minus(Duration.ofDays(30))));
    }
}

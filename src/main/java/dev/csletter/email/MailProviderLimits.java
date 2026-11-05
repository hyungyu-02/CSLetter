package dev.csletter.email;

import java.sql.Timestamp;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** 인증과 Letter가 하나의 Resend 계정 제한을 공유합니다. 잠근 채 HTTP를 호출하지 않습니다. */
@Service
public class MailProviderLimits {
    private final JdbcTemplate jdbc;
    private final EmailProperties properties;
    public MailProviderLimits(JdbcTemplate jdbc, EmailProperties properties) { this.jdbc=jdbc; this.properties=properties; }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public boolean reserve(String provider, Instant now) {
        jdbc.update("INSERT INTO email_provider_limits(provider,next_allowed_at) VALUES(?,?) ON CONFLICT DO NOTHING", provider, Timestamp.from(now));
        return jdbc.update("UPDATE email_provider_limits SET next_allowed_at=? WHERE provider=? AND next_allowed_at<=?",
                Timestamp.from(now.plusMillis(Math.max(0, properties.minIntervalMillis()))), provider, Timestamp.from(now)) == 1;
    }
}

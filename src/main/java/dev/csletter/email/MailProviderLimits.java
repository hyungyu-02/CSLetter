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

    public MailProviderLimits(JdbcTemplate jdbc, EmailProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }
    /** 이보다 오래 기다려야 하면(429 대기, 긴 줄) 기다리지 않습니다. 레터는 복구 작업이, 로그인은 사용자의 재요청이 이어받습니다. */
    static final Duration MAX_WAIT = Duration.ofSeconds(10);
    /** 레터 발송용: 다음 순서가 가까우면 그때까지 쉽니다. 순서를 예약하지는 않으므로 그사이 온 로그인 메일이 먼저 나갑니다. */
    public void awaitTurn(String provider, Clock clock) {
        var next = jdbc.queryForList(
                "SELECT next_allowed_at FROM email_provider_limits WHERE provider=?", Timestamp.class, provider);
        if (!next.isEmpty())
            pause(Duration.between(clock.instant(), next.getFirst().toInstant()));
    }
    /** 로그인 메일용: 겹친 요청을 실패시키지 않고 순서를 예약한 뒤 기다립니다. 대기가 너무 길면 false입니다. */
    public boolean awaitReserved(String provider, Instant now) {
        long interval = Math.max(0, properties.minIntervalMillis());
        jdbc.update(
                "INSERT INTO email_provider_limits(provider,next_allowed_at) VALUES(?,?) ON CONFLICT DO NOTHING",
                provider,
                Timestamp.from(now));
        var next = jdbc.queryForList(
                """
            UPDATE email_provider_limits SET next_allowed_at=GREATEST(next_allowed_at,?)+?*INTERVAL '1 millisecond'
            WHERE provider=? AND next_allowed_at<=? RETURNING next_allowed_at
            """,
                Timestamp.class,
                Timestamp.from(now),
                interval,
                provider,
                Timestamp.from(now.plus(MAX_WAIT)));
        if (next.isEmpty()) return false;
        pause(Duration.between(now, next.getFirst().toInstant().minusMillis(interval)));
        return true;
    }

    private static void pause(Duration wait) {
        if (wait.isNegative() || wait.isZero() || wait.compareTo(MAX_WAIT) > 0) return;
        try {
            Thread.sleep(wait.plusMillis(1));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for mail provider");
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reserve(String provider, Instant now) {
        jdbc.update(
                "INSERT INTO email_provider_limits(provider,next_allowed_at) VALUES(?,?) ON CONFLICT DO NOTHING",
                provider,
                Timestamp.from(now));
        return jdbc.update(
                        "UPDATE email_provider_limits SET next_allowed_at=? WHERE provider=? AND next_allowed_at<=?",
                        Timestamp.from(now.plusMillis(Math.max(0, properties.minIntervalMillis()))),
                        provider,
                        Timestamp.from(now))
                == 1;
    }
}

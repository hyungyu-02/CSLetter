package dev.csletter.auth;

import java.sql.Timestamp;
import java.time.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class RateLimitService {
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public RateLimitService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** 인증 실패로 요청 횟수가 롤백되지 않도록 독립 트랜잭션을 사용합니다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean allow(String scope, String subject, int maximum) {
        Instant now = clock.instant();
        Integer count = jdbc.queryForObject(
                """
            insert into auth_rate_limits (bucket_key, window_started_at, request_count) values (?, ?, 1)
            on conflict (bucket_key) do update set
                request_count = case when auth_rate_limits.window_started_at <= ? then 1
                    else least(auth_rate_limits.request_count + 1, ?) end,
                window_started_at = case when auth_rate_limits.window_started_at <= ? then excluded.window_started_at
                    else auth_rate_limits.window_started_at end
            returning request_count
            """,
                Integer.class,
                TokenSecrets.hash(scope + ":" + subject),
                Timestamp.from(now),
                Timestamp.from(now.minus(Duration.ofMinutes(15))),
                maximum + 1,
                Timestamp.from(now.minus(Duration.ofMinutes(15))));
        return count != null && count <= maximum;
    }
}

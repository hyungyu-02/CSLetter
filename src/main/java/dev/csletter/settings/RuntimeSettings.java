package dev.csletter.settings;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 재배포 없이 바꾸는 운영 설정입니다. 캐시하지 않아 다음 확인 시점부터 바로 적용됩니다.
 *
 * <p>일시정지는 환경변수로 켜 둔 기능을 멈추기만 합니다. 환경변수로 꺼 둔 기능은 여기서 켤 수 없습니다.
 * 그래서 시작할 때 하는 Provider 검증과 환경변수 비용 차단이 그대로 유효합니다.
 */
@Service
public class RuntimeSettings {
    public enum Key {
        GENERATION_PAUSED(0, 1),
        DELIVERY_PAUSED(0, 1),
        LLM_CALLS_PAUSED(0, 1),
        LLM_DAILY_CALL_LIMIT(1, 1000),
        AUTH_GLOBAL_LIMIT(1, 10000);
        private final int minimum, maximum;

        Key(int minimum, int maximum) {
            this.minimum = minimum;
            this.maximum = maximum;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public RuntimeSettings(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public boolean paused(Key key) {
        return number(key, 0) == 1;
    }

    /** 바꾼 값이 없으면 환경변수에서 온 기본값을 돌려줍니다. */
    public int number(Key key, int fallback) {
        return override(key).orElse(fallback);
    }

    public Optional<Integer> override(Key key) {
        return jdbc.queryForList("SELECT value FROM runtime_settings WHERE name=?", Integer.class, key.name()).stream()
                .findFirst();
    }

    /** null이면 바꾼 값을 지우고 기본값으로 돌아갑니다. */
    public void set(Key key, Integer value) {
        if (value == null) {
            jdbc.update("DELETE FROM runtime_settings WHERE name=?", key.name());
            return;
        }
        if (value < key.minimum || value > key.maximum) throw new IllegalArgumentException("Setting out of range");
        jdbc.update(
                """
            INSERT INTO runtime_settings(name,value,updated_at) VALUES(?,?,?)
            ON CONFLICT(name) DO UPDATE SET value=EXCLUDED.value,updated_at=EXCLUDED.updated_at
            """,
                key.name(),
                value,
                Timestamp.from(clock.instant()));
    }
}

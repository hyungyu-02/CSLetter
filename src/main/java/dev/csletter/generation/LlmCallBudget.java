package dev.csletter.generation;

import dev.csletter.settings.RuntimeSettings;
import java.sql.Date;
import java.time.*;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** 호출 수와 미사용 예약을 분리합니다. 실패/Timeout도 실제 요청을 시작하면 사용량으로 셉니다. */
@Service
public class LlmCallBudget {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final boolean enabled;
    private final int dailyLimit;
    private final RuntimeSettings settings;

    public LlmCallBudget(
            JdbcTemplate jdbc,
            Clock clock,
            @Value("${csletter.generation.calls-enabled:false}") boolean enabled,
            @Value("${csletter.generation.daily-call-limit:24}") int dailyLimit,
            RuntimeSettings settings) {
        if (dailyLimit < 1 || dailyLimit > 1000)
            throw new IllegalArgumentException("Daily LLM call limit must be 1..1000");
        this.jdbc = jdbc;
        this.clock = clock;
        this.enabled = enabled;
        this.dailyLimit = dailyLimit;
        this.settings = settings;
    }

    /** GenerationStore의 시도 확보 트랜잭션에 참여합니다. 거절은 시도 횟수를 소비하지 않습니다. */
    @Transactional
    public boolean allocate(UUID attempt, int calls) {
        if (calls < 1 || calls > 3) throw new IllegalArgumentException("Attempt budget must be 1..3 calls");
        if (!enabled()) return false;
        reclaimExpired();
        LocalDate date = today();
        if (!hold(date, calls)) return false;
        jdbc.update(
                "INSERT INTO llm_attempt_budgets(attempt_id,usage_date,remaining_calls) VALUES(?,?,?)",
                attempt,
                Date.valueOf(date),
                calls);
        return true;
    }

    /** HTTP 바로 전에 예약 1회를 실제 사용량으로 옮깁니다. 별도 트랜잭션이므로 실패해도 환불하지 않습니다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void consume(UUID attempt) {
        if (!enabled()) throw new GenerationFailure("LLM_CALLS_STOPPED", false);
        if (attempt == null) throw new GenerationFailure("LLM_ATTEMPT_BUDGET_REQUIRED", false);
        var rows = jdbc.queryForList(
                "SELECT b.usage_date,b.remaining_calls,a.status,a.started_at FROM llm_attempt_budgets b JOIN generation_attempts a ON a.id=b.attempt_id WHERE b.attempt_id=? FOR UPDATE OF b",
                attempt);
        if (rows.isEmpty() || ((Number) rows.getFirst().get("remaining_calls")).intValue() < 1)
            throw new GenerationFailure("LLM_ATTEMPT_BUDGET_EXHAUSTED", false);
        var row = rows.getFirst();
        if (!row.get("status").equals("PROCESSING")
                || !((java.sql.Timestamp) row.get("started_at"))
                        .toInstant()
                        .isAfter(clock.instant().minusSeconds(600))) throw new GenerationFailure("LEASE_LOST", false);
        int remaining = ((Number) row.get("remaining_calls")).intValue();
        LocalDate date = ((Date) row.get("usage_date")).toLocalDate();
        if (!date.equals(today())) {
            LocalDate current = today();
            if (!hold(current, remaining)) throw dailyLimit();
            unhold(date, remaining);
            jdbc.update(
                    "UPDATE llm_attempt_budgets SET usage_date=? WHERE attempt_id=?", Date.valueOf(current), attempt);
            date = current;
        }
        jdbc.update(
                "UPDATE llm_daily_usage SET call_count=call_count+1,reserved_calls=reserved_calls-1 WHERE usage_date=?",
                Date.valueOf(date));
        jdbc.update("UPDATE llm_attempt_budgets SET remaining_calls=remaining_calls-1 WHERE attempt_id=?", attempt);
    }

    /** 완료·실패·소유권 만료 시 미사용 예약만 반환합니다. 이미 시작한 호출은 유지합니다. */
    @Transactional
    public void release(UUID attempt) {
        var rows = jdbc.queryForList(
                "SELECT usage_date,remaining_calls FROM llm_attempt_budgets WHERE attempt_id=? FOR UPDATE", attempt);
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        int remaining = ((Number) row.get("remaining_calls")).intValue();
        if (remaining > 0) {
            unhold(((Date) row.get("usage_date")).toLocalDate(), remaining);
            jdbc.update("UPDATE llm_attempt_budgets SET remaining_calls=0 WHERE attempt_id=?", attempt);
        }
    }

    public boolean enabled() {
        return enabled && !settings.paused(RuntimeSettings.Key.LLM_CALLS_PAUSED);
    }

    public int limit() {
        return settings.number(RuntimeSettings.Key.LLM_DAILY_CALL_LIMIT, dailyLimit);
    }

    public String blockedCode() {
        return enabled() ? "LLM_DAILY_LIMIT" : "LLM_CALLS_STOPPED";
    }

    public Instant retryAt() {
        return enabled()
                ? today().plusDays(1).atStartOfDay(SEOUL).toInstant()
                : clock.instant().plusSeconds(60);
    }

    // 단독 호출 경로도 진행 중인 시도의 예약 예산을 침범하지 않습니다.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserve() {
        if (!enabled()) throw new GenerationFailure("LLM_CALLS_STOPPED", false);
        reclaimExpired();
        LocalDate date = today();
        jdbc.update(
                "INSERT INTO llm_daily_usage(usage_date,call_count,reserved_calls) VALUES(?,0,0) ON CONFLICT DO NOTHING",
                Date.valueOf(date));
        int updated = jdbc.update(
                "UPDATE llm_daily_usage SET call_count=call_count+1 WHERE usage_date=? AND call_count+reserved_calls<?",
                Date.valueOf(date),
                limit());
        if (updated == 0) throw dailyLimit();
    }

    private boolean hold(LocalDate date, int calls) {
        jdbc.update(
                "INSERT INTO llm_daily_usage(usage_date,call_count,reserved_calls) VALUES(?,0,0) ON CONFLICT DO NOTHING",
                Date.valueOf(date));
        return jdbc.update(
                        "UPDATE llm_daily_usage SET reserved_calls=reserved_calls+? WHERE usage_date=? AND call_count+reserved_calls+?<=?",
                        calls,
                        Date.valueOf(date),
                        calls,
                        limit())
                == 1;
    }

    private void unhold(LocalDate date, int calls) {
        jdbc.update(
                "UPDATE llm_daily_usage SET reserved_calls=reserved_calls-? WHERE usage_date=?",
                calls,
                Date.valueOf(date));
    }

    private void reclaimExpired() {
        var rows = jdbc.queryForList(
                """
                SELECT b.attempt_id,b.usage_date,b.remaining_calls FROM llm_attempt_budgets b
                JOIN generation_attempts a ON a.id=b.attempt_id JOIN topics t ON t.id=a.topic_id
                WHERE b.remaining_calls>0 AND (a.status<>'PROCESSING' OR a.started_at<=? OR t.status='ARCHIVED'
                    OR EXISTS(SELECT 1 FROM letters l WHERE l.topic_id=t.id))
                FOR UPDATE OF b SKIP LOCKED
                """,
                java.sql.Timestamp.from(clock.instant().minusSeconds(600)));
        for (var row : rows) {
            unhold(((Date) row.get("usage_date")).toLocalDate(), ((Number) row.get("remaining_calls")).intValue());
            jdbc.update("UPDATE llm_attempt_budgets SET remaining_calls=0 WHERE attempt_id=?", row.get("attempt_id"));
        }
    }

    private LocalDate today() {
        return clock.instant().atZone(SEOUL).toLocalDate();
    }

    private GenerationFailure dailyLimit() {
        return new GenerationFailure("LLM_DAILY_LIMIT", true, Duration.between(clock.instant(), retryAt()));
    }
}

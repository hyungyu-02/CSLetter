package dev.csletter.generation;

import java.time.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** KST 일별 HTTP 호출 수입니다. 실패/Timeout도 비용이 발생할 수 있어 환불하지 않습니다. */
@Service
public class LlmCallBudget {
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final boolean enabled;
    private final int dailyLimit;
    public LlmCallBudget(JdbcTemplate jdbc, Clock clock,
                         @Value("${csletter.generation.calls-enabled:false}") boolean enabled,
                         @Value("${csletter.generation.daily-call-limit:20}") int dailyLimit) {
        if(dailyLimit<1 || dailyLimit>1000) throw new IllegalArgumentException("Daily LLM call limit must be 1..1000");
        this.jdbc=jdbc; this.clock=clock; this.enabled=enabled; this.dailyLimit=dailyLimit;
    }
    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public void reserve() {
        if(!enabled) throw new GenerationFailure("LLM_CALLS_STOPPED",false);
        var now=clock.instant(); var zone=ZoneId.of("Asia/Seoul"); var date=now.atZone(zone).toLocalDate();
        var rows=jdbc.queryForList("""
            INSERT INTO llm_daily_usage(usage_date,call_count) VALUES(?,1)
            ON CONFLICT(usage_date) DO UPDATE SET call_count=llm_daily_usage.call_count+1
            WHERE llm_daily_usage.call_count < ? RETURNING call_count
            """, Integer.class, java.sql.Date.valueOf(date), dailyLimit);
        if(rows.isEmpty()) throw new GenerationFailure("LLM_DAILY_LIMIT",true,
                Duration.between(now,date.plusDays(1).atStartOfDay(zone).toInstant()));
    }
}

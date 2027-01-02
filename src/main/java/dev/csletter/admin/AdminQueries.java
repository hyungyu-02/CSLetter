package dev.csletter.admin;

import com.fasterxml.jackson.databind.*;
import dev.csletter.email.*;
import dev.csletter.generation.*;
import dev.csletter.scheduler.*;
import dev.csletter.settings.RuntimeSettings;
import dev.csletter.settings.RuntimeSettings.Key;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 관리자 화면 조회. 화면에 맞춘 집계라 엔티티를 거치지 않고 SQL 결과를 그대로 돌려줍니다. 비밀값은 싣지 않습니다. */
@Service
@Transactional(readOnly = true)
public class AdminQueries {
    static final int PAGE = 50;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final AdminRows db;
    private final AdminStatsQueries statsQueries;
    private final AdminMemberQueries memberQueries;
    private final AdminTopicQueries topicQueries;
    private final Clock clock;
    private final RuntimeSettings settings;
    private final LlmCallBudget budget;
    private final LlmProvider llm;
    private final LetterMailProvider mail;
    private final SchedulerProperties scheduler;
    private final GenerationProperties generation;
    private final ResearchProperties research;
    private final GenerationStore generationStore;
    private final AutomationService automation;
    private final int authGlobalLimit;
    private final int dailyCallLimit;
    private final boolean callsEnabled;

    public AdminQueries(
            JdbcTemplate jdbc,
            ObjectMapper json,
            Clock clock,
            RuntimeSettings settings,
            LlmCallBudget budget,
            LlmProvider llm,
            LetterMailProvider mail,
            SchedulerProperties scheduler,
            GenerationProperties generation,
            ResearchProperties research,
            GenerationStore generationStore,
            AutomationService automation,
            SafeMarkdown markdown,
            AdminAccess access,
            @Value("${csletter.auth.global-limit:300}") int authGlobalLimit,
            @Value("${csletter.generation.daily-call-limit:24}") int dailyCallLimit,
            @Value("${csletter.generation.calls-enabled:false}") boolean callsEnabled) {
        this.db = new AdminRows(jdbc, json);
        this.statsQueries = new AdminStatsQueries(db, clock, SEOUL);
        this.memberQueries = new AdminMemberQueries(db, access);
        this.topicQueries = new AdminTopicQueries(db, markdown);
        this.clock = clock;
        this.settings = settings;
        this.budget = budget;
        this.llm = llm;
        this.mail = mail;
        this.scheduler = scheduler;
        this.generation = generation;
        this.research = research;
        this.generationStore = generationStore;
        this.automation = automation;
        this.authGlobalLimit = authGlobalLimit;
        this.dailyCallLimit = dailyCallLimit;
        this.callsEnabled = callsEnabled;
    }

    public Map<String, Object> overview() {
        LocalDate today = today();
        var result = new LinkedHashMap<String, Object>();
        result.put("now", clock.instant());
        result.put("today", today);
        result.put(
                "members",
                db.row(
                        """
                SELECT count(*) AS total, count(*) FILTER (WHERE u.created_at>=?) AS new_week,
                       count(*) FILTER (WHERE s.status='ACTIVE') AS active, count(*) FILTER (WHERE s.status='PAUSED') AS paused,
                       count(*) FILTER (WHERE s.id IS NULL) AS unsubscribed, count(*) FILTER (WHERE\s"""
                                + AdminMemberQueries.BLOCK
                                + """
                       IS NOT NULL) AS blocked
                FROM users u LEFT JOIN subscriptions s ON s.user_id=u.id""",
                        ts(clock.instant().minus(Duration.ofDays(7)))));
        result.put(
                "content",
                db.row(
                        """
                SELECT (SELECT count(*) FROM letters WHERE status='ACTIVE') AS letters,
                       (SELECT count(*) FROM topics WHERE status<>'ARCHIVED') AS topics,
                       (SELECT min(n) FROM (SELECT (SELECT count(*) FROM letters l WHERE l.status='ACTIVE' AND NOT EXISTS(
                            SELECT 1 FROM letter_deliveries d WHERE d.user_id=s.user_id AND d.letter_id=l.id AND d.status='SENT')) AS n
                        FROM subscriptions s WHERE s.status='ACTIVE') runway) AS runway"""));
        result.put(
                "deliveries",
                db.row(
                        """
                SELECT count(*) FILTER (WHERE d.status='SENT') AS sent,
                       count(*) FILTER (WHERE d.status='SENT' AND d.sent_at>=?) AS sent_today,
                       count(*) FILTER (WHERE d.status<>'SENT') AS unsent, count(*) FILTER (WHERE\s"""
                                + AdminMemberQueries.HELD
                                + """
                ) AS held FROM letter_deliveries d LEFT JOIN delivery_dispatches x ON x.delivery_id=d.id""",
                        ts(today.atStartOfDay(SEOUL).toInstant())));
        var head = db.rows(
                """
                SELECT t.id,t.sort_order,t.category,t.question,j.status AS job_status,j.cycle,j.attempt_count,j.retry_at,j.failure_stage,j.failure_code
                FROM topics t LEFT JOIN topic_generation_jobs j ON j.topic_id=t.id
                WHERE t.status IN ('PENDING','DEFERRED') AND NOT EXISTS(SELECT 1 FROM letters l WHERE l.topic_id=t.id)
                ORDER BY t.sort_order,t.id LIMIT 1""");
        result.put("head", head.isEmpty() ? null : head.getFirst());
        result.put("llm", llmToday());
        result.put("runs", runs("WHERE r.slot_date=?", java.sql.Date.valueOf(today)));
        result.put("automationFailure", automation.lastFailure());
        result.put("switches", switches());
        return result;
    }

    public Map<String, Object> stats(int days) {
        return statsQueries.stats(days);
    }

    public Map<String, Object> members(String email, String state, int page) {
        return memberQueries.members(email, state, page);
    }

    public Map<String, Object> member(UUID id) {
        return memberQueries.member(id);
    }

    public Map<String, Object> topics(String query, String status, String category, int page) {
        return topicQueries.topics(query, status, category, page);
    }

    public Map<String, Object> topic(UUID id) {
        return topicQueries.topic(id);
    }

    public Map<String, Object> deliveries(String state, int page) {
        return memberQueries.deliveries(state, page);
    }

    public List<Map<String, Object>> runs() {
        return runs("");
    }

    private List<Map<String, Object>> runs(String where, Object... args) {
        return db.rows(
                """
                SELECT r.id,r.kind,r.slot_at,r.status,r.started_at,r.finished_at,r.result_code,r.topic_id,t.question,
                    count(g.user_id) AS targets, count(*) FILTER (WHERE g.result_code='ACCEPTED') AS accepted,
                    count(*) FILTER (WHERE g.result_code IN ('FAILED','DB_OR_DISPATCH_ERROR')) AS failed,
                    count(*) FILTER (WHERE g.result_code IN ('SKIPPED','SLOT_EXPIRED','HANDED_OFF')) AS other,
                    count(*) FILTER (WHERE g.status='PENDING') AS pending
                FROM scheduled_job_runs r LEFT JOIN topics t ON t.id=r.topic_id LEFT JOIN scheduled_delivery_targets g ON g.run_id=r.id\s"""
                        + where + " GROUP BY r.id,t.question ORDER BY r.slot_at DESC,r.kind LIMIT 60",
                args);
    }

    public Map<String, Object> settings() {
        var result = new LinkedHashMap<String, Object>();
        result.put("switches", switches());
        result.put(
                "limits",
                List.of(
                        limit(Key.LLM_DAILY_CALL_LIMIT, dailyCallLimit),
                        limit(Key.AUTH_GLOBAL_LIMIT, authGlobalLimit)));
        result.put("llm", llmToday());
        var server = new LinkedHashMap<String, Object>();
        server.put("메일 Provider", mail.name());
        server.put("LLM Provider", llm.name());
        server.put("작성 모델", generation.writerModel());
        server.put("검수 모델", generation.reviewerModel());
        server.put("조사 모델", research.model());
        server.put("출처 조사 방식", research.mode());
        server.put("작성 프롬프트", generation.writerPromptVersion());
        server.put("검수 프롬프트", generation.reviewerPromptVersion());
        server.put("LLM 응답 제한 시간", generation.timeoutSeconds() + "초");
        server.put("LLM 최대 출력 토큰", generation.maxOutputTokens());
        server.put(
                "복구 작업", scheduler.recovery().enabled() ? scheduler.recovery().intervalMillis() / 1000 + "초마다" : "꺼짐");
        result.put("server", server);
        return result;
    }

    public Map<String, Object> audit(int page) {
        return db.page(
                "SELECT a.id,a.created_at,u.email AS admin,a.action,a.target_id,a.detail FROM admin_audit_log a LEFT JOIN users u ON u.id=a.admin_user_id",
                "SELECT count(*) FROM admin_audit_log",
                "a.created_at DESC,a.id",
                page,
                List.of());
    }

    /** allowed는 서버 환경변수, paused는 관리자 일시정지입니다. 둘 다 맞아야 동작합니다. */
    private List<Map<String, Object>> switches() {
        return List.of(
                toggle(Key.DELIVERY_PAUSED, scheduler.delivery().enabled()),
                toggle(Key.GENERATION_PAUSED, scheduler.generation().enabled()),
                toggle(Key.LLM_CALLS_PAUSED, callsEnabled));
    }

    private Map<String, Object> toggle(Key key, boolean allowed) {
        return Map.of("key", key, "allowed", allowed, "paused", settings.paused(key));
    }

    private Map<String, Object> limit(Key key, int fallback) {
        return Map.of(
                "key",
                key,
                "value",
                settings.number(key, fallback),
                "fallback",
                fallback,
                "overridden",
                settings.override(key).isPresent());
    }

    private Map<String, Object> llmToday() {
        var result = new LinkedHashMap<>(db.row(
                "SELECT COALESCE(sum(call_count),0) AS used,COALESCE(sum(reserved_calls),0) AS reserved FROM llm_daily_usage WHERE usage_date=?",
                java.sql.Date.valueOf(today())));
        result.put("limit", budget.limit());
        return result;
    }

    private LocalDate today() {
        return clock.instant().atZone(SEOUL).toLocalDate();
    }

    private static Timestamp ts(Instant at) {
        return Timestamp.from(at);
    }
}

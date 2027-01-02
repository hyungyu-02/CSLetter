package dev.csletter.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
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
    /** 계정 차단과 90일 수신자 지문을 합친 실제 차단 상태. 스팸 신고를 우선합니다. */
    private static final String BLOCK =
            """
            (SELECT b.reason FROM (SELECT e.reason FROM email_suppressions e WHERE e.user_id=u.id
                UNION ALL SELECT r.reason FROM recipient_suppressions r WHERE r.expires_at>now()
                    AND r.recipient_hash=encode(sha256(convert_to('csletter-recipient/v1:' || u.email,'UTF8')),'hex')) b
             ORDER BY b.reason='COMPLAINED' DESC LIMIT 1)""";

    private static final String WEEKDAYS =
            "(SELECT string_agg(w.weekday,',') FROM subscription_schedules w WHERE w.subscription_id=s.id)";
    private static final String HELD = "d.status<>'SENT' AND x.failure_kind IN ('EXHAUSTED','REVIEW','PERMANENT')";
    private static final String DELIVERY =
            """
            SELECT d.id,d.user_id,u.email,l.topic_id,r.title,r.revision,d.scheduled_at,d.sent_at,d.status,d.attempt_count,d.failure_code,
                   x.failure_kind,x.retry_at,x.provider,COALESCE(x.outcome,'NONE') AS outcome,x.outcome_at,x.provider_message_id
            FROM letter_deliveries d JOIN users u ON u.id=d.user_id JOIN letters l ON l.id=d.letter_id
            JOIN letter_revisions r ON r.id=d.revision_id LEFT JOIN delivery_dispatches x ON x.delivery_id=d.id\s""";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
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
    private final SafeMarkdown markdown;
    private final AdminAccess access;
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
        this.jdbc = jdbc;
        this.json = json;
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
        this.markdown = markdown;
        this.access = access;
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
                row(
                        """
                SELECT count(*) AS total, count(*) FILTER (WHERE u.created_at>=?) AS new_week,
                       count(*) FILTER (WHERE s.status='ACTIVE') AS active, count(*) FILTER (WHERE s.status='PAUSED') AS paused,
                       count(*) FILTER (WHERE s.id IS NULL) AS unsubscribed, count(*) FILTER (WHERE\s"""
                                + BLOCK
                                + """
                       IS NOT NULL) AS blocked
                FROM users u LEFT JOIN subscriptions s ON s.user_id=u.id""",
                        ts(clock.instant().minus(Duration.ofDays(7)))));
        result.put(
                "content",
                row(
                        """
                SELECT (SELECT count(*) FROM letters WHERE status='ACTIVE') AS letters,
                       (SELECT count(*) FROM topics WHERE status<>'ARCHIVED') AS topics,
                       (SELECT min(n) FROM (SELECT (SELECT count(*) FROM letters l WHERE l.status='ACTIVE' AND NOT EXISTS(
                            SELECT 1 FROM letter_deliveries d WHERE d.user_id=s.user_id AND d.letter_id=l.id AND d.status='SENT')) AS n
                        FROM subscriptions s WHERE s.status='ACTIVE') runway) AS runway"""));
        result.put(
                "deliveries",
                row(
                        """
                SELECT count(*) FILTER (WHERE d.status='SENT') AS sent,
                       count(*) FILTER (WHERE d.status='SENT' AND d.sent_at>=?) AS sent_today,
                       count(*) FILTER (WHERE d.status<>'SENT') AS unsent, count(*) FILTER (WHERE\s"""
                                + HELD
                                + """
                ) AS held FROM letter_deliveries d LEFT JOIN delivery_dispatches x ON x.delivery_id=d.id""",
                        ts(today.atStartOfDay(SEOUL).toInstant())));
        var head = rows(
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

    /** 날짜는 모두 KST입니다. 탈퇴한 회원의 행은 삭제되므로 과거 가입·발송 수도 그만큼 줄어듭니다. */
    public Map<String, Object> stats(int days) {
        int span = Math.clamp(days, 7, 365);
        LocalDate from = today().minusDays(span - 1L);
        var since = ts(from.atStartOfDay(SEOUL).toInstant());
        var result = new LinkedHashMap<String, Object>();
        result.put("days", span);
        result.put(
                "daily",
                rows(
                        """
                WITH days AS (SELECT generate_series(CAST(? AS date), CAST(? AS date), INTERVAL '1 day')::date AS day),
                joined AS (SELECT (created_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS n FROM users WHERE created_at>=? GROUP BY 1),
                sent AS (SELECT (sent_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS n FROM letter_deliveries WHERE sent_at>=? GROUP BY 1),
                tries AS (SELECT (started_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) FILTER (WHERE status='PASSED') AS passed,
                    count(*) FILTER (WHERE status IN ('FAILED','ABANDONED')) AS failed FROM generation_attempts WHERE started_at>=? GROUP BY 1),
                calls AS (SELECT (created_at AT TIME ZONE 'Asia/Seoul')::date AS day, count(*) AS n, COALESCE(sum(input_tokens),0) AS input,
                    COALESCE(sum(output_tokens),0) AS output FROM generation_calls WHERE created_at>=? GROUP BY 1)
                SELECT d.day, COALESCE(j.n,0) AS signups, COALESCE(s.n,0) AS sent, COALESCE(t.passed,0) AS passed, COALESCE(t.failed,0) AS failed,
                    COALESCE(c.n,0) AS calls, COALESCE(c.input,0) AS input_tokens, COALESCE(c.output,0) AS output_tokens
                FROM days d LEFT JOIN joined j USING(day) LEFT JOIN sent s USING(day) LEFT JOIN tries t USING(day) LEFT JOIN calls c USING(day)
                ORDER BY d.day""",
                        java.sql.Date.valueOf(from),
                        java.sql.Date.valueOf(today()),
                        since,
                        since,
                        since,
                        since));
        result.put(
                "outcomes",
                rows(
                        """
                SELECT x.outcome AS name, count(*) AS count FROM letter_deliveries d JOIN delivery_dispatches x ON x.delivery_id=d.id
                WHERE d.sent_at>=? GROUP BY 1 ORDER BY 2 DESC""",
                        since));
        result.put(
                "deliveryFailures",
                rows(
                        """
                SELECT d.failure_code AS name, count(*) AS count FROM letter_deliveries d WHERE d.status='FAILED' GROUP BY 1 ORDER BY 2 DESC"""));
        result.put(
                "generationFailures",
                rows(
                        """
                SELECT COALESCE(failure_stage,'-') || ' / ' || COALESCE(failure_code,'-') AS name, count(*) AS count FROM generation_attempts
                WHERE status IN ('FAILED','ABANDONED') AND started_at>=? GROUP BY 1 ORDER BY 2 DESC""",
                        since));
        result.put(
                "models",
                rows(
                        """
                SELECT role, COALESCE(actual_model,requested_model) AS model, count(*) AS calls, COALESCE(sum(input_tokens),0) AS input_tokens,
                    COALESCE(sum(cached_input_tokens),0) AS cached_tokens, COALESCE(sum(output_tokens),0) AS output_tokens
                FROM generation_calls WHERE created_at>=? GROUP BY 1,2 ORDER BY 1,2""",
                        since));
        result.put(
                "weekdays",
                rows(
                        """
                SELECT w.day AS name, count(s.id) AS count
                FROM unnest(ARRAY['MONDAY','TUESDAY','WEDNESDAY','THURSDAY','FRIDAY']) WITH ORDINALITY AS w(day,position)
                LEFT JOIN subscription_schedules d ON d.weekday=w.day LEFT JOIN subscriptions s ON s.id=d.subscription_id AND s.status='ACTIVE'
                GROUP BY w.day,w.position ORDER BY w.position"""));
        result.put(
                "progress",
                rows(
                        """
                SELECT b.name, count(p.user_id) AS count
                FROM (VALUES (1,'0통',0,0),(2,'1–5통',1,5),(3,'6–20통',6,20),(4,'21–60통',21,60),(5,'61통 이상',61,1000000)) AS b(position,name,low,high)
                LEFT JOIN (SELECT s.user_id,(SELECT count(*) FROM letter_deliveries d WHERE d.user_id=s.user_id AND d.status='SENT') AS received
                    FROM subscriptions s WHERE s.status='ACTIVE') p ON p.received BETWEEN b.low AND b.high
                GROUP BY b.position,b.name ORDER BY b.position"""));
        result.put(
                "categories",
                rows(
                        """
                SELECT t.category AS name, count(*) AS topics, count(l.id) AS letters,
                    COALESCE(sum((SELECT count(*) FROM letter_deliveries d WHERE d.letter_id=l.id AND d.status='SENT')),0) AS sent
                FROM topics t LEFT JOIN letters l ON l.topic_id=t.id AND l.status='ACTIVE' WHERE t.status<>'ARCHIVED'
                GROUP BY 1 ORDER BY min(t.sort_order)"""));
        return result;
    }

    public Map<String, Object> members(String email, String state, int page) {
        var args = new ArrayList<Object>();
        String where = " WHERE true";
        if (email != null && !email.isBlank()) {
            where += " AND position(? IN u.email)>0";
            args.add(email.strip().toLowerCase(Locale.ROOT));
        }
        where += switch (state == null ? "" : state) {
            case "" -> "";
            case "ACTIVE", "PAUSED" -> " AND s.status='" + state + "'";
            case "NONE" -> " AND s.id IS NULL";
            case "BLOCKED" -> " AND " + BLOCK + " IS NOT NULL";
            default -> throw new IllegalArgumentException("Unknown member state");
        };
        String from = " FROM users u LEFT JOIN subscriptions s ON s.user_id=u.id";
        return page(
                "SELECT u.id,u.email,u.created_at,s.status," + WEEKDAYS + " AS weekdays," + BLOCK
                        + """
                 AS block_reason,(SELECT count(*) FROM letter_deliveries d WHERE d.user_id=u.id AND d.status='SENT') AS received,
                (SELECT max(d.sent_at) FROM letter_deliveries d WHERE d.user_id=u.id) AS last_sent_at"""
                        + from + where,
                "SELECT count(*)" + from + where,
                "u.created_at DESC,u.id",
                page,
                args);
    }

    public Map<String, Object> member(UUID id) {
        var found = rows(
                """
                SELECT u.id,u.email,u.created_at,u.email_verified_at,u.privacy_version,u.privacy_consented_at,s.status,s.created_at AS subscribed_at,
                    s.schedule_changed_at,s.last_delivery_slot,s.consent_version,s.consented_at,"""
                        + WEEKDAYS + " AS weekdays," + BLOCK
                        + """
                 AS block_reason FROM users u LEFT JOIN subscriptions s ON s.user_id=u.id WHERE u.id=?""",
                id);
        if (found.isEmpty()) throw new AdminProblem(404, "USER_NOT_FOUND");
        var result = new LinkedHashMap<String, Object>(found.getFirst());
        result.put("admin", access.isAdminEmail((String) result.get("email")));
        result.put("deliveries", rows(DELIVERY + "WHERE d.user_id=? ORDER BY d.scheduled_at DESC", id));
        return result;
    }

    public Map<String, Object> topics(String query, String status, String category, int page) {
        var args = new ArrayList<Object>();
        String where = " WHERE true";
        if (!query.isBlank()) {
            where += " AND position(lower(?) IN lower(t.question))>0";
            args.add(query.strip());
        }
        if (!status.isBlank()) {
            where += " AND t.status=?";
            args.add(status);
        }
        if (!category.isBlank()) {
            where += " AND t.category=?";
            args.add(category);
        }
        String from =
                " FROM topics t LEFT JOIN letters l ON l.topic_id=t.id LEFT JOIN topic_generation_jobs j ON j.topic_id=t.id";
        var result = page(
                """
                SELECT t.id,t.sort_order,t.category,t.question,t.status,j.status AS job_status,j.failure_code,j.retry_at,
                    (SELECT max(r.revision) FROM letter_revisions r WHERE r.letter_id=l.id) AS revision,
                    (SELECT count(*) FROM letter_deliveries d WHERE d.letter_id=l.id AND d.status='SENT') AS sent"""
                        + from + where,
                "SELECT count(*)" + from + where,
                "t.sort_order,t.id",
                page,
                args);
        result.put(
                "categories",
                jdbc.queryForList(
                        "SELECT category FROM topics GROUP BY category ORDER BY min(sort_order)", String.class));
        return result;
    }

    public Map<String, Object> topic(UUID id) {
        var found = rows(
                """
                SELECT t.id,t.sort_order,t.category,t.question,t.status,t.created_at,l.id AS letter_id,l.status AS letter_status,l.created_at AS published_at,
                    (SELECT count(*) FROM letter_deliveries d WHERE d.letter_id=l.id AND d.status='SENT') AS sent,
                    (SELECT count(*) FROM letter_deliveries d WHERE d.letter_id=l.id AND d.status<>'SENT') AS unsent
                FROM topics t LEFT JOIN letters l ON l.topic_id=t.id WHERE t.id=?""",
                id);
        if (found.isEmpty()) throw new AdminProblem(404, "TOPIC_NOT_FOUND");
        var result = new LinkedHashMap<String, Object>(found.getFirst());
        result.put(
                "sources",
                jdbc.queryForList("SELECT url FROM topic_sources WHERE topic_id=? ORDER BY url", String.class, id));
        var revisions = rows(
                "SELECT revision,title,content_markdown,created_at FROM letter_revisions WHERE letter_id=? ORDER BY revision DESC",
                result.get("letterId"));
        revisions.forEach(revision -> revision.put("html", markdown.toHtml((String) revision.get("contentMarkdown"))));
        result.put("revisions", revisions);
        var job = rows(
                "SELECT status,cycle,attempt_count,started_at,completed_at,retry_at,failure_stage,failure_code FROM topic_generation_jobs WHERE topic_id=?",
                id);
        result.put("job", job.isEmpty() ? null : job.getFirst());
        result.put(
                "attempts",
                rows(
                        "SELECT id,cycle,attempt,status,started_at,completed_at,failure_stage,failure_code,draft,review,rule_issues,research FROM generation_attempts WHERE topic_id=? ORDER BY cycle DESC,attempt DESC",
                        id));
        result.put(
                "calls",
                rows(
                        """
                SELECT c.attempt_id,c.role,c.status,c.requested_model,c.actual_model,c.prompt_version,c.input_tokens,c.cached_input_tokens,c.output_tokens,c.failure_code,c.created_at
                FROM generation_calls c JOIN generation_attempts a ON a.id=c.attempt_id WHERE a.topic_id=? ORDER BY c.created_at""",
                        id));
        return result;
    }

    public Map<String, Object> deliveries(String state, int page) {
        String where =
                switch (state) {
                    case "" -> "WHERE true";
                    case "SENT" -> "WHERE d.status='SENT'";
                    case "HELD" -> "WHERE " + HELD;
                    case "WAITING" ->
                        "WHERE d.status<>'SENT' AND (x.failure_kind IS NULL OR x.failure_kind IN ('RETRYABLE','UNKNOWN'))";
                    case "UNDELIVERED" -> "WHERE x.outcome IN ('FAILED','BOUNCED','COMPLAINED','SUPPRESSED')";
                    default -> throw new IllegalArgumentException("Unknown delivery state");
                };
        return page(
                DELIVERY + where,
                "SELECT count(*) FROM letter_deliveries d LEFT JOIN delivery_dispatches x ON x.delivery_id=d.id "
                        + where,
                "d.scheduled_at DESC,d.id",
                page,
                List.of());
    }

    public List<Map<String, Object>> runs() {
        return runs("");
    }

    private List<Map<String, Object>> runs(String where, Object... args) {
        return rows(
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
        return page(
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
        var result = new LinkedHashMap<>(row(
                "SELECT COALESCE(sum(call_count),0) AS used,COALESCE(sum(reserved_calls),0) AS reserved FROM llm_daily_usage WHERE usage_date=?",
                java.sql.Date.valueOf(today())));
        result.put("limit", budget.limit());
        return result;
    }

    private Map<String, Object> page(String select, String count, String order, int page, List<Object> args) {
        if (page < 0 || page > 100_000) throw new IllegalArgumentException("Invalid page");
        var paged = new ArrayList<>(args);
        paged.add(PAGE);
        paged.add((long) page * PAGE);
        var result = new LinkedHashMap<String, Object>();
        result.put("items", rows(select + " ORDER BY " + order + " LIMIT ? OFFSET ?", paged.toArray()));
        result.put("total", jdbc.queryForObject(count, Long.class, args.toArray()));
        result.put("page", page);
        result.put("size", PAGE);
        return result;
    }

    private Map<String, Object> row(String sql, Object... args) {
        return rows(sql, args).getFirst();
    }

    /** 열 이름은 camelCase로, 시각·JSONB는 응답에 바로 쓸 수 있는 형식으로 바꿉니다. */
    private List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.query(
                sql,
                (rs, index) -> {
                    var meta = rs.getMetaData();
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= meta.getColumnCount(); i++)
                        row.put(
                                camel(meta.getColumnLabel(i)),
                                meta.getColumnTypeName(i).equals("jsonb")
                                        ? tree(rs.getString(i))
                                        : value(rs.getObject(i)));
                    return row;
                },
                args);
    }

    private static Object value(Object raw) {
        if (raw instanceof Timestamp at) return at.toInstant();
        if (raw instanceof java.sql.Date date) return date.toLocalDate();
        return raw;
    }

    private JsonNode tree(String stored) {
        try {
            return stored == null ? null : json.readTree(stored);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid stored JSON");
        }
    }

    private static String camel(String name) {
        var result = new StringBuilder();
        for (String part : name.split("_"))
            result.append(result.isEmpty() ? part : Character.toUpperCase(part.charAt(0)) + part.substring(1));
        return result.toString();
    }

    private LocalDate today() {
        return clock.instant().atZone(SEOUL).toLocalDate();
    }

    private static Timestamp ts(Instant at) {
        return Timestamp.from(at);
    }
}

package dev.csletter.monitoring;

import dev.csletter.generation.LlmCallBudget;
import dev.csletter.settings.RuntimeSettings;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.MultiGauge;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 서비스·콘텐츠·발송 상태를 DB 집계로 노출합니다.
 *
 * <p>Prometheus 스크레이프마다 쿼리하지 않도록 주기적으로 갱신한 스냅샷을 게이지로 내보냅니다.
 * 누적 값(시도·토큰·이벤트 수)도 DB 기준이라 앱 재시작과 무관하게 이어집니다.
 * 사용자 식별자·이메일은 라벨에 넣지 않으며, 라벨 값은 모두 상태 코드처럼 개수가 제한된 값입니다.
 */
@Component
public class ServiceMetrics {
    private static final Logger log = LoggerFactory.getLogger(ServiceMetrics.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final Map<String, MultiGauge> gauges = new HashMap<>();
    private final MeterRegistry registry;
    private final AtomicLong lastRefresh = new AtomicLong();
    private final Counter refreshFailures;
    private final boolean scheduledRefresh;

    public ServiceMetrics(
            JdbcTemplate jdbc,
            Clock clock,
            MeterRegistry registry,
            LlmCallBudget budget,
            RuntimeSettings settings,
            @Value("${csletter.auth.global-limit:300}") int authGlobalLimit,
            @Value("${csletter.metrics.scheduled-refresh:true}") boolean scheduledRefresh) {
        this.scheduledRefresh = scheduledRefresh;
        this.jdbc = jdbc;
        this.clock = clock;
        this.registry = registry;
        Gauge.builder("csletter.llm.daily.limit", budget::limit)
                .description("Configured daily LLM call limit")
                .register(registry);
        Gauge.builder(
                        "csletter.auth.global.limit",
                        () -> settings.number(RuntimeSettings.Key.AUTH_GLOBAL_LIMIT, authGlobalLimit))
                .description("Configured service-wide magic-link requests per 15 minutes")
                .register(registry);
        Gauge.builder("csletter.llm.calls.enabled", () -> budget.enabled() ? 1 : 0)
                .description("1 when paid LLM calls are enabled")
                .register(registry);
        Gauge.builder("csletter.metrics.refresh.timestamp", lastRefresh, AtomicLong::get)
                .baseUnit("seconds")
                .description("Last successful DB metrics refresh (epoch seconds)")
                .register(registry);
        refreshFailures = Counter.builder("csletter.metrics.refresh.failures")
                .description("DB metrics refresh failures")
                .register(registry);
    }

    /**
     * 주기 집계. 테스트 프로필에서는 끕니다(csletter.metrics.scheduled-refresh=false): 테스트 준비 단계의
     * TRUNCATE와 집계 쿼리가 서로 다른 순서로 테이블 잠금을 잡아 교착이 나고, 그 결과 테스트가 간헐 실패했습니다.
     */
    @Scheduled(fixedDelayString = "${csletter.metrics.refresh-millis:60000}")
    void scheduledRefresh() {
        if (scheduledRefresh) refresh();
    }

    public void refresh() {
        try {
            refreshUsers();
            refreshContent();
            refreshGeneration();
            refreshLlm();
            refreshDelivery();
            lastRefresh.set(clock.instant().getEpochSecond());
        } catch (Exception failure) {
            refreshFailures.increment();
            log.warn("Service metrics refresh failed: {}", failure.getClass().getSimpleName());
        }
    }

    private void refreshUsers() {
        rows(
                "csletter.users",
                "Registered users by email verification state",
                List.of("state"),
                """
                SELECT CASE WHEN email_verified_at IS NULL THEN 'unverified' ELSE 'verified' END, count(*)
                FROM users GROUP BY 1""");
        rows(
                "csletter.subscriptions",
                "Subscriptions by status",
                List.of("status"),
                "SELECT status, count(*) FROM subscriptions GROUP BY status");
        rows(
                "csletter.subscription.weekdays",
                "Active subscriptions selecting each weekday",
                List.of("weekday"),
                """
                SELECT w.weekday, count(*) FROM subscription_schedules w
                JOIN subscriptions s ON s.id = w.subscription_id WHERE s.status = 'ACTIVE' GROUP BY w.weekday""");
    }

    private void refreshContent() {
        rows(
                "csletter.topics",
                "Curriculum topics by status",
                List.of("status"),
                "SELECT status, count(*) FROM topics GROUP BY status");
        rows(
                "csletter.letters",
                "Letters by status",
                List.of("status"),
                "SELECT status, count(*) FROM letters GROUP BY status");
        // 활성 구독자별로 아직 받지 않은 ACTIVE Letter 수. 최솟값이 0에 가까우면 곧 보낼 콘텐츠가 없습니다.
        rows(
                "csletter.content.runway",
                "Unsent active letters per active subscriber",
                List.of("stat"),
                """
                WITH runway AS (
                    SELECT s.user_id, (SELECT count(*) FROM letters l WHERE l.status = 'ACTIVE'
                        AND NOT EXISTS (SELECT 1 FROM letter_deliveries d WHERE d.user_id = s.user_id AND d.letter_id = l.id)) AS letters
                    FROM subscriptions s JOIN users u ON u.id = s.user_id
                    WHERE s.status = 'ACTIVE' AND u.email_verified_at IS NOT NULL)
                SELECT 'min', COALESCE(min(letters), 0) FROM runway
                UNION ALL SELECT 'max', COALESCE(max(letters), 0) FROM runway""");
    }

    private void refreshGeneration() {
        rows(
                "csletter.generation.jobs",
                "Topic generation jobs by status",
                List.of("status"),
                "SELECT status, count(*) FROM topic_generation_jobs GROUP BY status");
        rows(
                "csletter.generation.attempts",
                "Generation attempts (cumulative) by status and failure",
                List.of("status", "stage", "code"),
                """
                SELECT status, COALESCE(failure_stage, 'NONE'), COALESCE(failure_code, 'NONE'), count(*)
                FROM generation_attempts GROUP BY 1, 2, 3""");
        // 생성은 sort_order 순으로만 진행되므로, 가장 앞의 미완료 토픽이 전체 진행을 막습니다.
        rows(
                "csletter.generation.head",
                "First incomplete topic that gates generation and delivery",
                List.of("field"),
                """
                WITH head AS (
                    SELECT t.id, t.sort_order FROM topics t
                    WHERE t.status IN ('PENDING', 'DEFERRED') AND NOT EXISTS (SELECT 1 FROM letters l WHERE l.topic_id = t.id)
                    ORDER BY t.sort_order, t.id LIMIT 1)
                SELECT 'sort_order', COALESCE((SELECT sort_order FROM head), 0)
                UNION ALL SELECT 'cycle', COALESCE((SELECT j.cycle FROM topic_generation_jobs j JOIN head h ON h.id = j.topic_id), 0)
                UNION ALL SELECT 'attempts', (SELECT count(*) FROM generation_attempts a JOIN head h ON h.id = a.topic_id)
                UNION ALL SELECT 'first_attempt_timestamp', COALESCE((SELECT EXTRACT(EPOCH FROM min(a.started_at))
                    FROM generation_attempts a JOIN head h ON h.id = a.topic_id), 0)
                UNION ALL SELECT 'retry_timestamp', COALESCE((SELECT EXTRACT(EPOCH FROM j.retry_at)
                    FROM topic_generation_jobs j JOIN head h ON h.id = j.topic_id), 0)""");
        // 맨 앞 토픽 생성 작업의 마지막 실패 단계·코드. 알림 문구에 원인을 싣기 위한 지표로, 실패 기록이 없으면 시계열이 없습니다.
        // stage·code는 앱이 정한 상수라 라벨 개수가 한정됩니다.
        rows(
                "csletter.generation.head.failure",
                "Last failure of the generation job that gates generation (1 while recorded)",
                List.of("job_status", "stage", "code"),
                """
                SELECT j.status, j.failure_stage, j.failure_code, 1 FROM topic_generation_jobs j
                JOIN (SELECT t.id FROM topics t
                    WHERE t.status IN ('PENDING', 'DEFERRED') AND NOT EXISTS (SELECT 1 FROM letters l WHERE l.topic_id = t.id)
                    ORDER BY t.sort_order, t.id LIMIT 1) h ON h.id = j.topic_id
                WHERE j.failure_code IS NOT NULL""");
    }

    private void refreshLlm() {
        LocalDate today = clock.instant().atZone(SEOUL).toLocalDate();
        rows(
                "csletter.llm.calls.today",
                "LLM calls used and reserved for today (Asia/Seoul)",
                List.of("kind"),
                """
                SELECT 'used', COALESCE(sum(call_count), 0) FROM llm_daily_usage WHERE usage_date = ?
                UNION ALL SELECT 'reserved', COALESCE(sum(reserved_calls), 0) FROM llm_daily_usage WHERE usage_date = ?""",
                java.sql.Date.valueOf(today),
                java.sql.Date.valueOf(today));
        rows(
                "csletter.llm.calls",
                "LLM calls (cumulative) by role and status",
                List.of("role", "status"),
                "SELECT role, status, count(*) FROM generation_calls GROUP BY role, status");
        rows(
                "csletter.llm.tokens",
                "LLM tokens (cumulative) by role, model and type",
                List.of("role", "model", "type"),
                """
                SELECT role, COALESCE(actual_model, requested_model), 'input', COALESCE(sum(input_tokens), 0) FROM generation_calls GROUP BY 1, 2
                UNION ALL SELECT role, COALESCE(actual_model, requested_model), 'cached_input', COALESCE(sum(cached_input_tokens), 0) FROM generation_calls GROUP BY 1, 2
                UNION ALL SELECT role, COALESCE(actual_model, requested_model), 'output', COALESCE(sum(output_tokens), 0) FROM generation_calls GROUP BY 1, 2""");
    }

    private void refreshDelivery() {
        rows(
                "csletter.deliveries",
                "Letter deliveries by status",
                List.of("status"),
                "SELECT status, count(*) FROM letter_deliveries GROUP BY status");
        rows(
                "csletter.dispatch.outcomes",
                "Provider dispatch outcomes (cumulative)",
                List.of("outcome", "failure"),
                """
                SELECT outcome, COALESCE(failure_kind, 'NONE'), count(*) FROM delivery_dispatches GROUP BY 1, 2""");
        rows(
                "csletter.email.events",
                "Email provider webhook events (cumulative) by type",
                List.of("type"),
                "SELECT event_type, count(*) FROM email_provider_events GROUP BY event_type");
        rows(
                "csletter.email.suppressions",
                "Suppressed users by reason",
                List.of("reason"),
                "SELECT reason, count(*) FROM email_suppressions GROUP BY reason");
        rows(
                "csletter.auth.mail.requests",
                "Magic-link mail requests (cumulative)",
                List.of(),
                "SELECT count(*) FROM auth_mail_requests");
        // RateLimitService가 저장하는 지문(SHA-256)과 같은 계산입니다.
        rows(
                "csletter.auth.global.requests",
                "Service-wide magic-link requests in the current 15-minute window",
                List.of(),
                """
                SELECT COALESCE(max(request_count), 0) FROM auth_rate_limits
                WHERE bucket_key = encode(sha256(convert_to('generate-global:all', 'UTF8')), 'hex') AND window_started_at > ?""",
                java.sql.Timestamp.from(clock.instant().minus(java.time.Duration.ofMinutes(15))));
    }

    /** 마지막 열은 값, 앞 열은 순서대로 태그입니다. 사라진 조합은 다음 갱신에서 제거됩니다. */
    private void rows(String name, String description, List<String> tags, String sql, Object... args) {
        var multi = gauges.computeIfAbsent(
                name, key -> MultiGauge.builder(key).description(description).register(registry));
        List<MultiGauge.Row<?>> result = jdbc.query(
                sql,
                (rs, index) -> {
                    var tagList = new ArrayList<Tag>();
                    for (int i = 0; i < tags.size(); i++)
                        tagList.add(Tag.of(tags.get(i), String.valueOf(rs.getString(i + 1))));
                    return MultiGauge.Row.of(Tags.of(tagList), rs.getDouble(tags.size() + 1));
                },
                args);
        multi.register(result, true);
    }
}

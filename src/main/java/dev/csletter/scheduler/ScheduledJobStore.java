package dev.csletter.scheduler;

import dev.csletter.generation.GenerationStore;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 예약 슬롯과 미처리 대상만 보관합니다. 외부 호출은 이 트랜잭션 밖입니다. */
@Service
@Transactional
public class ScheduledJobStore {
    public static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Duration LEASE = Duration.ofMinutes(15);
    private static final Logger log = LoggerFactory.getLogger(ScheduledJobStore.class);
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final GenerationStore generation;
    private final Environment environment;

    public ScheduledJobStore(JdbcTemplate jdbc, Clock clock, GenerationStore generation, Environment environment) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.generation = generation;
        this.environment = environment;
    }

    public record Run(UUID id, String kind, Instant slot, UUID topic, UUID lease) {}
    /**
     * 크론이 정각보다 조금 일찍 불려도(호스트 시계가 뒤로 보정된 경우 등) 그 슬롯으로 받아들입니다.
     * 이른 호출은 슬롯만 예약하고, 실제 실행은 정각 이후 복구 작업이 이어갑니다.
     */
    static final Duration EARLY_TOLERANCE = Duration.ofMinutes(2);
    /** 정각 이후 이 시간 안에는 늦은 크론 호출과 복구 작업의 따라잡기가 그날 슬롯을 시작할 수 있습니다. */
    static final Duration LATE_GRACE = Duration.ofMinutes(30);

    /** 크론 호출. 허용 범위 밖이면 아무것도 만들지 않고 WARN 로그만 남깁니다. */
    public Optional<Run> begin(String kind) {
        Instant now = clock.instant();
        var slot = admissibleSlot(kind, now);
        if (slot.isEmpty()) {
            log.warn("Scheduled {} trigger at {} is outside the slot admission window; skipped", kind, now);
            return Optional.empty();
        }
        Duration offset = Duration.between(slot.get(), now);
        if (offset.isNegative())
            log.warn(
                    "Scheduled {} trigger fired {} ms before slot {}; the run is reserved and starts at the slot",
                    kind,
                    offset.negated().toMillis(),
                    slot.get());
        else if (offset.compareTo(Duration.ofMinutes(1)) >= 0)
            log.warn("Scheduled {} trigger fired {} s after slot {}", kind, offset.toSeconds(), slot.get());
        return open(kind, slot.get());
    }

    /**
     * 복구 작업의 따라잡기. 정각부터 LATE_GRACE 안인데 오늘 슬롯 실행이 아예 없으면 만듭니다.
     * 이미 실행이 있으면 건드리지 않습니다(이어서 처리하는 것은 resumable()의 몫).
     */
    public Optional<Run> catchUp(String kind) {
        Instant now = clock.instant();
        var slot = admissibleSlot(kind, now).filter(s -> !now.isBefore(s));
        if (slot.isEmpty()) return Optional.empty();
        long existing = jdbc.queryForObject(
                "SELECT count(*) FROM scheduled_job_runs WHERE kind=? AND slot_date=?",
                Long.class,
                kind,
                slot.get().atZone(SEOUL).toLocalDate());
        if (existing > 0) return Optional.empty();
        log.warn(
                "Missed {} slot {} had no run; recovery is starting it {} s late",
                kind,
                slot.get(),
                Duration.between(slot.get(), now).toSeconds());
        return open(kind, slot.get());
    }

    /**
     * 관리자가 놓친 오늘 작업을 시작합니다. LATE_GRACE가 지났어도 같은 날이면 허용합니다.
     * 시작할 수 없으면 이유 코드를 예외로 알립니다. 이미 만든 실행은 다시 만들지 않습니다.
     */
    public Optional<Run> startToday(String kind) {
        Instant now = clock.instant();
        LocalDate date = now.atZone(SEOUL).toLocalDate();
        if (!runsOn(kind, date)) throw new IllegalStateException("NOT_A_WEEKDAY");
        Instant slot =
                date.atTime(kind.equals("GENERATION") ? 2 : 8, 0).atZone(SEOUL).toInstant();
        if (now.isBefore(slot)) throw new IllegalStateException("BEFORE_SLOT");
        if (jdbc.queryForObject(
                        "SELECT count(*) FROM scheduled_job_runs WHERE kind=? AND slot_date=?", Long.class, kind, date)
                > 0) throw new IllegalStateException("ALREADY_STARTED");
        return open(kind, slot);
    }

    /** 생성은 월~토, 발송은 월~금입니다. AutomationScheduler의 크론과 같아야 합니다. */
    private static boolean runsOn(String kind, LocalDate date) {
        return date.getDayOfWeek().getValue() <= (kind.equals("GENERATION") ? 6 : 5);
    }

    /** now가 [슬롯 - EARLY_TOLERANCE, 슬롯 + LATE_GRACE) 안에 드는, 그 작업이 있는 날의 슬롯. */
    static Optional<Instant> admissibleSlot(String kind, Instant now) {
        int hour = kind.equals("GENERATION") ? 2 : 8;
        // 이른 호출이 자정을 넘기 직전일 수 있어 허용 오차만큼 뒤의 날짜로 슬롯을 정합니다.
        LocalDate date = now.plus(EARLY_TOLERANCE).atZone(SEOUL).toLocalDate();
        if (!runsOn(kind, date)) return Optional.empty();
        Instant slot = date.atTime(hour, 0).atZone(SEOUL).toInstant();
        if (now.isBefore(slot.minus(EARLY_TOLERANCE)) || !now.isBefore(slot.plus(LATE_GRACE))) return Optional.empty();
        return Optional.of(slot);
    }

    private Optional<Run> open(String kind, Instant slot) {
        Instant now = clock.instant();
        LocalDate date = slot.atZone(SEOUL).toLocalDate();
        // 정각 전이면 시작·재개 시각을 정각으로 둡니다. claim()이 정각 전에는 실행을 넘겨주지 않고,
        // DELIVERY last_run 지표(MAX(started_at))도 오늘 08:00 이전으로 보이지 않습니다.
        Instant start = now.isBefore(slot) ? slot : now;
        UUID id = UUID.randomUUID();
        int inserted = jdbc.update(
                "INSERT INTO scheduled_job_runs(id,kind,slot_date,slot_at,status,started_at,resume_at) VALUES(?,?,?,?,'RUNNING',?,?) ON CONFLICT(kind,slot_date) DO NOTHING",
                id,
                kind,
                date,
                ts(slot),
                ts(start),
                ts(start));
        if (inserted == 1) {
            if (kind.equals("GENERATION")) {
                var next = generation.nextSourcedTopic(generationScope());
                if (next.isPresent())
                    jdbc.update("UPDATE scheduled_job_runs SET topic_id=? WHERE id=?", next.get(), id);
                else finishEmpty(id, emptyGenerationCode());
            } else {
                String restriction = environment.matchesProfiles("local")
                        ? " AND EXISTS(SELECT 1 FROM development_mail_users m WHERE m.user_id=u.id)"
                        : "";
                jdbc.update(
                        """
                    INSERT INTO scheduled_delivery_targets(run_id,user_id,retry_at)
                    SELECT ?,u.id,? FROM users u JOIN subscriptions s ON s.user_id=u.id
                    JOIN subscription_schedules w ON w.subscription_id=s.id
                    WHERE u.email_verified_at IS NOT NULL AND s.status='ACTIVE' AND w.weekday=? AND s.schedule_changed_at<?
                    AND NOT EXISTS(SELECT 1 FROM email_suppressions x WHERE x.user_id=u.id)
                    AND NOT EXISTS(SELECT 1 FROM recipient_suppressions r
                        WHERE r.recipient_hash=encode(sha256(convert_to('csletter-recipient/v1:' || u.email,'UTF8')),'hex') AND r.expires_at>?)
                    """
                                + restriction,
                        id,
                        ts(now),
                        date.getDayOfWeek().name(),
                        ts(slot),
                        ts(now));
            }
        }
        UUID runId = jdbc.queryForObject(
                "SELECT id FROM scheduled_job_runs WHERE kind=? AND slot_date=?", UUID.class, kind, date);
        return claim(runId);
    }

    public Optional<Run> claim(UUID id) {
        var row = jdbc.queryForMap("SELECT * FROM scheduled_job_runs WHERE id=? FOR UPDATE", id);
        if (!row.get("status").equals("RUNNING")
                || at(row.get("resume_at")).isAfter(clock.instant())
                || (row.get("lease_until") != null && at(row.get("lease_until")).isAfter(clock.instant())))
            return Optional.empty();
        UUID token = UUID.randomUUID();
        jdbc.update(
                "UPDATE scheduled_job_runs SET lease_token=?,lease_until=? WHERE id=?",
                token,
                ts(clock.instant().plus(LEASE)),
                id);
        return Optional.of(
                new Run(id, (String) row.get("kind"), at(row.get("slot_at")), (UUID) row.get("topic_id"), token));
    }

    public boolean refresh(Run run) {
        return jdbc.update(
                        "UPDATE scheduled_job_runs SET lease_until=? WHERE id=? AND status='RUNNING' AND lease_token=? AND lease_until>?",
                        ts(clock.instant().plus(LEASE)),
                        run.id(),
                        run.lease(),
                        ts(clock.instant()))
                == 1;
    }

    public List<UUID> resumable() {
        return jdbc.queryForList(
                "SELECT id FROM scheduled_job_runs WHERE status='RUNNING' AND resume_at<=? AND (lease_until IS NULL OR lease_until<=?) ORDER BY slot_at,id LIMIT 25",
                UUID.class,
                ts(clock.instant()),
                ts(clock.instant()));
    }

    public List<UUID> targets(Run run) {
        return jdbc.queryForList(
                "SELECT user_id FROM scheduled_delivery_targets WHERE run_id=? AND status='PENDING' AND retry_at<=? ORDER BY user_id LIMIT 25",
                UUID.class,
                run.id(),
                ts(clock.instant()));
    }

    public void targetResult(Run run, UUID user, UUID delivery, String code) {
        if (!refresh(run)) return;
        jdbc.update(
                "UPDATE scheduled_delivery_targets SET status='DONE',delivery_id=?,result_code=?,completed_at=? WHERE run_id=? AND user_id=? AND status='PENDING'",
                delivery,
                code,
                ts(clock.instant()),
                run.id(),
                user);
    }

    public void targetError(Run run, UUID user) {
        if (!refresh(run)) return;
        jdbc.update(
                "UPDATE scheduled_delivery_targets SET retry_at=?,result_code='DB_OR_DISPATCH_ERROR' WHERE run_id=? AND user_id=? AND status='PENDING'",
                ts(clock.instant().plusSeconds(60)),
                run.id(),
                user);
    }

    public void finishDelivery(Run run) {
        if (!refresh(run)) return;
        // 다음 날짜에 새 Delivery를 소급 생성하지 않습니다. 이미 시작한 Delivery는 별도 복구합니다.
        if (!run.slot()
                .atZone(SEOUL)
                .toLocalDate()
                .equals(clock.instant().atZone(SEOUL).toLocalDate()))
            jdbc.update(
                    "UPDATE scheduled_delivery_targets SET status='DONE',result_code='SLOT_EXPIRED',completed_at=? WHERE run_id=? AND status='PENDING'",
                    ts(clock.instant()),
                    run.id());
        long pending = jdbc.queryForObject(
                "SELECT count(*) FROM scheduled_delivery_targets WHERE run_id=? AND status='PENDING'",
                Long.class,
                run.id());
        if (pending == 0) complete(run, "TARGETS_ASSESSED");
        else release(run, "BATCH_PENDING");
    }

    public void complete(Run run, String code) {
        jdbc.update(
                "UPDATE scheduled_job_runs SET status='COMPLETED',finished_at=?,result_code=?,lease_token=NULL,lease_until=NULL WHERE id=? AND lease_token=? AND lease_until>?",
                ts(clock.instant()),
                code,
                run.id(),
                run.lease(),
                ts(clock.instant()));
    }

    public void release(Run run, String code) {
        jdbc.update(
                "UPDATE scheduled_job_runs SET resume_at=?,result_code=?,lease_token=NULL,lease_until=NULL WHERE id=? AND lease_token=? AND lease_until>?",
                ts(clock.instant().plusSeconds(30)),
                code,
                run.id(),
                run.lease(),
                ts(clock.instant()));
    }

    private void finishEmpty(UUID id, String code) {
        jdbc.update(
                "UPDATE scheduled_job_runs SET status='COMPLETED',finished_at=?,result_code=? WHERE id=?",
                ts(clock.instant()),
                code,
                id);
    }

    public String localRecipientRestriction() {
        return environment.matchesProfiles("local")
                ? " AND EXISTS(SELECT 1 FROM development_mail_users m WHERE m.user_id=u.id)"
                : "";
    }

    public List<UUID> generationScope() {
        if (environment.matchesProfiles("local"))
            return jdbc.queryForList("SELECT topic_id FROM development_generation_topics", UUID.class);
        if (environment.matchesProfiles("prod"))
            return jdbc.queryForList(
                    "SELECT t.id FROM topics t WHERE NOT EXISTS(SELECT 1 FROM development_generation_topics d WHERE d.topic_id=t.id) AND NOT EXISTS(SELECT 1 FROM topic_sources s WHERE s.topic_id=t.id AND s.fixture_key IS NOT NULL)",
                    UUID.class);
        return null;
    }

    public Optional<UUID> recoverableGenerationTopic() {
        return generation
                .nextSourcedTopic(generationScope())
                .filter(id -> jdbc.queryForObject(
                                "SELECT count(*) FROM topic_generation_jobs WHERE topic_id=? AND status IN ('WAITING','DEFERRED','PROCESSING')",
                                Long.class,
                                id)
                        > 0);
    }

    public boolean generationMayRun(UUID topic) {
        // 공개·보관된 예약 대상은 execute에서 기존 완료 처리를 이어갑니다.
        if (jdbc.queryForObject(
                        "SELECT count(*) FROM topics t WHERE t.id=? AND (t.status='ARCHIVED' OR EXISTS(SELECT 1 FROM letters l WHERE l.topic_id=t.id))",
                        Long.class,
                        topic)
                > 0) return true;
        return generation
                .firstIncompleteTopic(generationScope())
                .filter(topic::equals)
                .isPresent();
    }

    private String emptyGenerationCode() {
        var scope = generationScope();
        if (scope != null && scope.isEmpty()) return "NO_TOPICS_IN_SCOPE";
        String restriction =
                scope == null ? "" : " AND t.id IN (" + String.join(",", Collections.nCopies(scope.size(), "?")) + ")";
        Object[] args = scope == null ? new Object[0] : scope.toArray();
        long count = jdbc.queryForObject(
                "SELECT count(*) FROM topics t WHERE t.status IN ('PENDING','DEFERRED') AND NOT EXISTS(SELECT 1 FROM letters l WHERE l.topic_id=t.id)"
                        + restriction,
                Long.class,
                args);
        if (count == 0) return "NO_TOPICS";
        var first = generation.firstIncompleteTopic(scope);
        boolean sourced = first.isPresent()
                && jdbc.queryForObject("SELECT count(*) FROM topic_sources WHERE topic_id=?", Long.class, first.get())
                        > 0;
        return sourced ? "NOT_READY" : "MISSING_SOURCES";
    }

    static Timestamp ts(Instant value) {
        return Timestamp.from(value);
    }

    static Instant at(Object value) {
        return ((Timestamp) value).toInstant();
    }
}

package dev.csletter.scheduler;

import static dev.csletter.scheduler.ScheduledJobStore.*;

import dev.csletter.auth.AuthMailStore;
import dev.csletter.delivery.*;
import dev.csletter.email.LetterMailProvider;
import dev.csletter.generation.*;
import dev.csletter.settings.RuntimeSettings;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 실행 계층. M4/M5 상태 전이·외부 호출을 재사용하며 긴 DB 트랜잭션을 열지 않습니다. */
@Service
public class AutomationService {
    private static final Logger log = LoggerFactory.getLogger(AutomationService.class);
    private final ScheduledJobStore jobs;
    private final LetterGenerationService generation;
    private final LetterDispatchService delivery;
    private final DispatchStore dispatches;
    private final AuthMailStore authMail;
    private final LlmProvider llm;
    private final LetterMailProvider mail;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final RuntimeSettings settings;
    private final AtomicReference<String> lastFailure = new AtomicReference<>("NONE");

    public AutomationService(
            ScheduledJobStore jobs,
            LetterGenerationService generation,
            LetterDispatchService delivery,
            LlmProvider llm,
            LetterMailProvider mail,
            JdbcTemplate jdbc,
            Clock clock,
            DispatchStore dispatches,
            AuthMailStore authMail,
            RuntimeSettings settings) {
        this.settings = settings;
        this.jobs = jobs;
        this.generation = generation;
        this.delivery = delivery;
        this.llm = llm;
        this.mail = mail;
        this.jdbc = jdbc;
        this.clock = clock;
        this.dispatches = dispatches;
        this.authMail = authMail;
    }

    public void generation() {
        if (!llm.name().equals("disabled"))
            safely("GENERATION", () -> jobs.begin("GENERATION").ifPresent(this::execute));
    }

    public void delivery() {
        if (!mail.name().equals("disabled"))
            safely("DELIVERY", () -> jobs.begin("DELIVERY").ifPresent(this::execute));
    }
    /** 크론이 오늘 슬롯을 만들지 못했으면(늦게 기동, 범위 밖 호출 등) 정각 후 LATE_GRACE 안에서만 대신 시작합니다. */
    public void catchUpGeneration() {
        if (!llm.name().equals("disabled"))
            safely("CATCHUP_GENERATION", () -> jobs.catchUp("GENERATION").ifPresent(this::execute));
    }

    public void catchUpDelivery() {
        if (!mail.name().equals("disabled"))
            safely("CATCHUP_DELIVERY", () -> jobs.catchUp("DELIVERY").ifPresent(this::execute));
    }
    /** 관리자가 놓친 오늘 작업을 시작합니다. 슬롯은 바로 만들고 외부 호출은 executor에서 실행합니다. */
    public void startToday(String kind, java.util.concurrent.Executor executor) {
        if ((kind.equals("GENERATION") ? llm.name() : mail.name()).equals("disabled"))
            throw new IllegalStateException("PROVIDER_DISABLED");
        jobs.startToday(kind).ifPresent(run -> executor.execute(() -> execute(run)));
    }

    private boolean paused(String kind) {
        return settings.paused(
                kind.equals("GENERATION")
                        ? RuntimeSettings.Key.GENERATION_PAUSED
                        : RuntimeSettings.Key.DELIVERY_PAUSED);
    }

    public String lastFailure() {
        return lastFailure.get();
    }

    public void recover() {
        safely("RECOVERY_EVENTS", () -> {
            // 수신 기록 커밋 직후 종료돼도 기존 Message ID/검증된 Delivery 태그로 다시 적용합니다.
            // Provider 조회나 발송은 하지 않으며 알 수 없는 메시지는 배치를 차지하지 않습니다.
            var ids = jdbc.queryForList(
                    """
                SELECT x.delivery_id FROM delivery_dispatches x
                WHERE x.provider='resend'
                AND EXISTS(SELECT 1 FROM email_provider_events e WHERE e.provider=x.provider
                    AND e.processed_at IS NULL AND (e.message_id=x.provider_message_id
                        OR (x.provider_message_id IS NULL AND x.first_attempt_at IS NOT NULL AND e.correlation_id=x.delivery_id)))
                ORDER BY x.delivery_id LIMIT 25
                """,
                    UUID.class);
            for (var id : ids) safely("RECOVERY_DELIVERY_EVENT", () -> dispatches.replayPending(dispatches.info(id)));
            var messages = jdbc.queryForList(
                    """
                SELECT a.provider_message_id FROM auth_mail_requests a
                WHERE a.provider_message_id IS NOT NULL
                AND EXISTS(SELECT 1 FROM email_provider_events e WHERE e.provider='resend'
                    AND e.message_id=a.provider_message_id AND e.processed_at IS NULL)
                ORDER BY a.created_at,a.id LIMIT 25
                """,
                    String.class);
            for (var message : messages) safely("RECOVERY_AUTH_EVENT", () -> authMail.event(message, null));
        });
        safely("RECOVERY_DELIVERY", () -> {
            if (mail.name().equals("disabled") || paused("DELIVERY")) return;
            Instant now = clock.instant();
            String recipientScope = jobs.localRecipientRestriction();
            var ids = jdbc.queryForList(
                    """
                SELECT d.id FROM letter_deliveries d JOIN users u ON u.id=d.user_id
                JOIN subscriptions s ON s.user_id=u.id JOIN letters l ON l.id=d.letter_id AND l.status='ACTIVE' LEFT JOIN delivery_dispatches x ON x.delivery_id=d.id
                WHERE d.status<>'SENT' AND u.email_verified_at IS NOT NULL AND s.status='ACTIVE'
                AND NOT EXISTS(SELECT 1 FROM email_suppressions e WHERE e.user_id=u.id)
                AND NOT EXISTS(SELECT 1 FROM recipient_suppressions r
                    WHERE r.recipient_hash=encode(sha256(convert_to('csletter-recipient/v1:' || u.email,'UTF8')),'hex') AND r.expires_at>?)
                AND (x.failure_kind IS NULL OR x.failure_kind IN ('RETRYABLE','UNKNOWN'))
                AND (x.first_attempt_at IS NOT NULL OR (s.last_delivery_slot IS NOT NULL AND s.schedule_changed_at<s.last_delivery_slot
                    AND (s.last_delivery_slot AT TIME ZONE 'Asia/Seoul')::time='08:00:00'
                    AND (s.last_delivery_slot AT TIME ZONE 'Asia/Seoul')::date=(CAST(? AS TIMESTAMPTZ) AT TIME ZONE 'Asia/Seoul')::date
                    AND EXISTS(SELECT 1 FROM subscription_schedules w WHERE w.subscription_id=s.id AND w.weekday=
                        CASE EXTRACT(ISODOW FROM s.last_delivery_slot AT TIME ZONE 'Asia/Seoul')::int
                        WHEN 1 THEN 'MONDAY' WHEN 2 THEN 'TUESDAY' WHEN 3 THEN 'WEDNESDAY' WHEN 4 THEN 'THURSDAY' WHEN 5 THEN 'FRIDAY' ELSE '' END)))
                AND (d.status<>'PROCESSING' OR x.started_at<=?)
                AND (x.retry_at IS NULL OR x.retry_at<=? OR x.first_attempt_at<=?)
                """
                            + recipientScope + " ORDER BY d.created_at,d.id LIMIT 25",
                    UUID.class,
                    ts(now),
                    ts(now),
                    ts(now.minusSeconds(300)),
                    ts(now),
                    ts(now.minus(Duration.ofHours(23))));
            for (var id : ids) safely("RECOVERY_DELIVERY_MEMBER", () -> delivery.recover(id));
        });
        safely("RECOVERY_RUNS", () -> {
            for (var id : jobs.resumable())
                safely("RECOVERY_RUN", () -> jobs.claim(id).ifPresent(this::execute));
        });
        safely("RECOVERY_GENERATION", () -> {
            if (llm.name().equals("disabled") || paused("GENERATION")) return;
            jobs.recoverableGenerationTopic().ifPresent(generation::generate);
        });
    }

    private void execute(Run run) {
        try {
            if (run.kind().equals("GENERATION")) {
                if (llm.name().equals("disabled")) {
                    jobs.release(run, "PROVIDER_DISABLED");
                    return;
                }
                if (paused("GENERATION")) {
                    jobs.release(run, "PAUSED");
                    return;
                }
                if (!jobs.refresh(run)) return;
                if (!jobs.generationMayRun(run.topic())) {
                    jobs.release(run, "WAITING_FOR_EARLIER_TOPIC");
                    return;
                }
                var result = generation.generate(run.topic());
                String state = (String) ((Map<?, ?>) result.get("job")).get("status");
                if (result.get("topicStatus").equals("ARCHIVED")) jobs.complete(run, "GENERATION_TOPIC_ARCHIVED");
                else if (result.get("topicStatus").equals("GENERATED") && "NOT_STARTED".equals(state))
                    jobs.complete(run, "GENERATION_ALREADY_PUBLISHED");
                else if (state == null || state.equals("NOT_STARTED")) jobs.release(run, "GENERATION_NOT_STARTED");
                else jobs.complete(run, "GENERATION_" + state);
                return;
            }
            if (!run.slot()
                    .atZone(SEOUL)
                    .toLocalDate()
                    .equals(clock.instant().atZone(SEOUL).toLocalDate())) {
                jobs.finishDelivery(run);
                return;
            }
            if (mail.name().equals("disabled")) {
                jobs.release(run, "PROVIDER_DISABLED");
                return;
            }
            // 처리한 대상은 DONE이 되거나 60초 뒤로 미뤄지므로, 지금 보낼 대상이 없을 때까지 쉬지 않고 이어갑니다.
            for (var batch = jobs.targets(run); !batch.isEmpty(); batch = jobs.targets(run)) {
                for (var user : batch) {
                    if (!run.slot()
                            .atZone(SEOUL)
                            .toLocalDate()
                            .equals(clock.instant().atZone(SEOUL).toLocalDate())) {
                        jobs.finishDelivery(run);
                        return;
                    }
                    // 보내는 중에 일시정지해도 다음 회원부터 멈춥니다. 같은 날 재개하면 남은 회원에게 이어서 보냅니다.
                    if (paused("DELIVERY")) {
                        jobs.release(run, "PAUSED");
                        return;
                    }
                    if (!jobs.refresh(run)) return;
                    try {
                        var result = delivery.sendDue(user, run.slot());
                        if (result.isPresent()) {
                            var info = result.get();
                            String code = info.status().equals("SENT")
                                    ? "ACCEPTED"
                                    : info.status().equals("FAILED") ? "FAILED" : "HANDED_OFF";
                            jobs.targetResult(run, user, info.deliveryId(), code);
                        } else {
                            // 이전 작업이 접수 성공 후 checkpoint 전에 종료된 경우도 기존 슬롯으로만 조회합니다.
                            var prior = jdbc.queryForList(
                                    "SELECT d.id FROM letter_deliveries d JOIN subscriptions s ON s.user_id=d.user_id WHERE d.user_id=? AND d.status='SENT' AND (d.scheduled_at=? OR (s.last_delivery_slot=? AND d.sent_at>=?)) ORDER BY d.sent_at DESC LIMIT 1",
                                    UUID.class,
                                    user,
                                    ts(run.slot()),
                                    ts(run.slot()),
                                    ts(run.slot()));
                            jobs.targetResult(
                                    run,
                                    user,
                                    prior.isEmpty() ? null : prior.getFirst(),
                                    prior.isEmpty() ? "SKIPPED" : "ACCEPTED");
                        }
                    } catch (Exception failure) {
                        recordFailure("DELIVERY_MEMBER");
                        jobs.targetError(run, user);
                    }
                }
            }
            jobs.finishDelivery(run);
        } catch (Exception failure) {
            recordFailure(run.kind());
            jobs.release(run, "RUN_ERROR");
        }
    }

    private void safely(String role, Runnable action) {
        try {
            action.run();
        } catch (Exception failure) {
            recordFailure(role);
        }
    }

    private void recordFailure(String role) {
        lastFailure.set(role + "_ERROR");
        log.warn("Automation failure code={}_ERROR", role);
    }
}

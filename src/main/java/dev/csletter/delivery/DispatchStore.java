package dev.csletter.delivery;

import dev.csletter.curriculum.LetterStatus;
import dev.csletter.email.*;
import dev.csletter.subscription.*;
import dev.csletter.user.UserRepository;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 외부 통신을 하지 않는 짧은 트랜잭션: 소유권 확보, 고정 요청 저장, 결과 기록. */
@Service
@Transactional
public class DispatchStore {
    public record Attempt(UUID deliveryId, UUID lease, String key, String payload) {
        @Override
        public String toString() {
            return "Attempt[deliveryId=" + deliveryId + ", payload=redacted]";
        }
    }

    public record DispatchInfo(
            UUID deliveryId,
            String provider,
            String messageId,
            String status,
            String failureKind,
            Instant retryAt,
            String outcome) {}

    private final UserRepository users;
    private final LetterDeliveryRepository deliveries;
    private final SubscriptionRepository subscriptions;
    private final JdbcTemplate jdbc;
    private final LetterMailProvider provider;
    private final LetterEmailRenderer renderer;
    private final EmailProperties properties;
    private final Clock clock;
    private final MailProviderLimits providerLimits;
    private final RecipientPolicy recipients;
    private final TransactionTemplate eventTransactions;

    public DispatchStore(
            UserRepository users,
            LetterDeliveryRepository deliveries,
            SubscriptionRepository subscriptions,
            JdbcTemplate jdbc,
            LetterMailProvider provider,
            LetterEmailRenderer renderer,
            EmailProperties properties,
            Clock clock,
            MailProviderLimits providerLimits,
            RecipientPolicy recipients,
            PlatformTransactionManager transactions) {
        this.users = users;
        this.deliveries = deliveries;
        this.subscriptions = subscriptions;
        this.jdbc = jdbc;
        this.provider = provider;
        this.renderer = renderer;
        this.properties = properties;
        this.clock = clock;
        this.providerLimits = providerLimits;
        this.recipients = recipients;
        this.eventTransactions = new TransactionTemplate(transactions);
    }

    public Optional<Attempt> claim(UUID id, boolean scheduled) {
        var delivery = locked(id);
        var user = delivery.getUser();
        var subscription = subscriptions.findByUserId(user.getId());
        if (delivery.getStatus() == DeliveryStatus.SENT || !receivable(delivery)) return Optional.empty();
        if (scheduled
                && (subscription.get().getLastDeliverySlot() == null
                        || !subscription.get().isDueAt(subscription.get().getLastDeliverySlot())))
            return Optional.empty();
        Instant now = clock.instant();
        var rows = dispatch(id);
        if (rows.isEmpty()) {
            // 원문 Revision뿐 아니라 템플릿・주소・헤더・토큰도 고정해야 Resend 재시도가 같은 요청입니다.
            String payload;
            try {
                payload = renderer.render(DeliveryPlan.from(delivery), user.getEmail(), now);
            } catch (IllegalArgumentException exception) {
                jdbc.update(
                        "INSERT INTO delivery_dispatches(delivery_id,provider,idempotency_key,payload,failure_kind) VALUES(?,?,?,'{}'::jsonb,'PERMANENT')",
                        id,
                        provider.name(),
                        "csletter/" + id);
                delivery.start();
                delivery.fail("RENDER_INVALID");
                return Optional.empty();
            }
            jdbc.update(
                    "INSERT INTO delivery_dispatches(delivery_id,provider,idempotency_key,payload) VALUES(?,?,?,CAST(? AS JSONB))",
                    id,
                    provider.name(),
                    "csletter/" + id,
                    payload);
            rows = dispatch(id);
        }
        var row = rows.getFirst();
        if (!provider.name().equals(row.get("provider"))) {
            block(id, "REVIEW");
            return Optional.empty();
        }
        if (delivery.getStatus() == DeliveryStatus.PROCESSING) {
            Instant started = instant(row.get("started_at"));
            if (started != null && now.isBefore(started.plus(Duration.ofMinutes(5)))) return Optional.empty();
            delivery.fail("STALE_ATTEMPT");
            if (!provider.supportsIdempotency() || row.get("first_attempt_at") == null) {
                release(id, "REVIEW", null);
                return Optional.empty();
            }
            release(id, "UNKNOWN", now);
            row = dispatch(id).getFirst();
        }
        if (scheduled && restartOnNewSlot(delivery, row, subscription.get().getLastDeliverySlot(), now))
            row = dispatch(id).getFirst();
        String failure = (String) row.get("failure_kind");
        if (Set.of("PERMANENT", "EXHAUSTED", "REVIEW").contains(failure == null ? "" : failure))
            return Optional.empty();
        Instant first = instant(row.get("first_attempt_at"));
        if (first != null && !now.isBefore(first.plus(Duration.ofHours(23)))) {
            block(id, "REVIEW");
            return Optional.empty();
        }
        if (delivery.getAttemptCount() >= 5) {
            block(id, "EXHAUSTED");
            return Optional.empty();
        }
        Instant retry = instant(row.get("retry_at"));
        if (retry != null && now.isBefore(retry)) return Optional.empty();
        // Provider 공통 대기는 HTTP 요청 없이 즉시 반환합니다. 다른 사용자의 동시 요청도 제한합니다.
        if (!reserveProvider(now)) return Optional.empty();
        UUID lease = UUID.randomUUID();
        delivery.start();
        jdbc.update(
                "UPDATE delivery_dispatches SET first_attempt_at=COALESCE(first_attempt_at,?), started_at=?,lease_token=?,failure_kind=NULL,retry_at=NULL WHERE delivery_id=?",
                Timestamp.from(now),
                Timestamp.from(now),
                lease,
                id);
        return Optional.of(new Attempt(
                id,
                lease,
                (String) row.get("idempotency_key"),
                jdbc.queryForObject(
                        "SELECT payload::text FROM delivery_dispatches WHERE delivery_id=?", String.class, id)));
    }

    private boolean receivable(LetterDelivery delivery) {
        var user = delivery.getUser();
        return user.getEmailVerifiedAt() != null
                && subscriptions
                        .findByUserId(user.getId())
                        .filter(s -> s.getStatus() == SubscriptionStatus.ACTIVE)
                        .isPresent()
                && delivery.getLetter().getStatus() == LetterStatus.ACTIVE
                && !recipients.blocked(user.getEmail())
                && jdbc.queryForObject(
                                "SELECT count(*) FROM email_suppressions WHERE user_id=?", Integer.class, user.getId())
                        == 0;
    }
    /**
     * 관리자가 멈춘 발송을 다시 시작합니다. 자동 복구가 건드리지 않는 PERMANENT·EXHAUSTED·REVIEW도 풀어 줍니다.
     * 결과를 모르는 요청은 23시간 안이면 멱등 키를 유지해 중복을 막습니다. 확실히 거절된 PERMANENT는 새 키를 씁니다.
     */
    public void restartManually(UUID id) {
        var delivery = locked(id);
        if (delivery.getStatus() == DeliveryStatus.SENT) throw new EmailProblem(409, "ALREADY_SENT");
        if (delivery.getStatus() == DeliveryStatus.PROCESSING) throw new EmailProblem(409, "DELIVERY_IN_PROGRESS");
        if (!receivable(delivery)) throw new EmailProblem(409, "RECIPIENT_NOT_RECEIVABLE");
        var rows = dispatch(id);
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        if (!provider.name().equals(row.get("provider"))) throw new EmailProblem(409, "PROVIDER_CHANGED");
        if (delivery.getStatus() == DeliveryStatus.FAILED) delivery.restart();
        if ("RENDER_INVALID".equals(delivery.getFailureCode())) {
            jdbc.update("DELETE FROM delivery_dispatches WHERE delivery_id=?", id); // 본문이 없으므로 다시 만듭니다.
            return;
        }
        Instant first = instant(row.get("first_attempt_at"));
        boolean newKey = "PERMANENT".equals(row.get("failure_kind"))
                || (first != null && !clock.instant().isBefore(first.plus(Duration.ofHours(23))));
        if (newKey)
            jdbc.update(
                    "UPDATE delivery_dispatches SET idempotency_key=?,first_attempt_at=NULL,failure_kind=NULL,retry_at=NULL WHERE delivery_id=?",
                    "csletter/" + id + "/manual/" + clock.instant().toEpochMilli(),
                    id);
        else jdbc.update("UPDATE delivery_dispatches SET failure_kind=NULL,retry_at=NULL WHERE delivery_id=?", id);
    }

    public DispatchInfo record(Attempt attempt, ProviderResult result) {
        var delivery = locked(attempt.deliveryId());
        var row = dispatch(attempt.deliveryId()).getFirst();
        if (result.kind() == ProviderResult.Kind.ACCEPTED) {
            accept(delivery, result.messageId(), clock.instant());
            applyPending(delivery, result.messageId());
            applyOutcome(
                    delivery,
                    result.outcome(),
                    clock.instant(),
                    !result.outcome().equals("NONE"));
        } else if (delivery.getStatus() == DeliveryStatus.PROCESSING
                && attempt.lease().equals(row.get("lease_token"))) {
            delivery.fail(result.code());
            String kind = result.kind().name();
            if (result.kind() == ProviderResult.Kind.UNKNOWN && !provider.supportsIdempotency()) kind = "REVIEW";
            else if (delivery.getAttemptCount() >= 5 && result.kind() != ProviderResult.Kind.PERMANENT)
                kind = "EXHAUSTED";
            long seconds =
                    switch (delivery.getAttemptCount()) {
                        case 1 -> 60;
                        case 2 -> 300;
                        case 3 -> 1800;
                        default -> 7200;
                    };
            Duration wait = Duration.ofSeconds(seconds).compareTo(result.retryAfter()) >= 0
                    ? Duration.ofSeconds(seconds)
                    : result.retryAfter();
            Instant retry = Set.of("RETRYABLE", "UNKNOWN").contains(kind)
                    ? clock.instant().plus(wait)
                    : null;
            release(delivery.getId(), kind, retry);
            if (result.code().equals("RATE_LIMITED"))
                jdbc.update(
                        "UPDATE email_provider_limits SET next_allowed_at=GREATEST(next_allowed_at,?) WHERE provider=?",
                        Timestamp.from(clock.instant().plus(wait)),
                        provider.name());
        }
        return info(delivery.getId());
    }
    /**
     * 지난 발송일에 끝내 보내지 못한 레터를 다음 발송일에 같은 본문으로 다시 시작합니다.
     * 멱등 키가 살아 있는 23시간 안이면 키를 유지하고, 지났으면 새 키를 씁니다. 하루 종일 결과를 모른 채 끝난 요청이
     * 실제로는 접수됐다면 드물게 두 번 갈 수 있지만, 구독이 영영 멈추는 것보다 낫다고 판단했습니다.
     * 주소·요청이 거절된 PERMANENT와 Provider가 바뀐 REVIEW는 다시 보내도 같으므로 시작하지 않습니다.
     */
    private boolean restartOnNewSlot(LetterDelivery delivery, Map<String, Object> row, Instant slot, Instant now) {
        Instant first = instant(row.get("first_attempt_at"));
        if (delivery.getStatus() != DeliveryStatus.FAILED
                || !provider.supportsIdempotency()
                || first == null
                || !first.isBefore(slot)
                || "PERMANENT".equals(row.get("failure_kind"))) return false;
        boolean keyExpired = !now.isBefore(first.plus(Duration.ofHours(23)));
        if (!keyExpired && !"EXHAUSTED".equals(row.get("failure_kind"))) return false; // 진행 중인 재시도를 그대로 이어갑니다.
        delivery.restart();
        if (keyExpired)
            jdbc.update(
                    "UPDATE delivery_dispatches SET idempotency_key=?,first_attempt_at=NULL,failure_kind=NULL,retry_at=NULL WHERE delivery_id=?",
                    "csletter/" + delivery.getId() + "/" + slot.getEpochSecond(),
                    delivery.getId());
        else
            jdbc.update(
                    "UPDATE delivery_dispatches SET failure_kind=NULL,retry_at=NULL WHERE delivery_id=?",
                    delivery.getId());
        return true;
    }

    private void block(UUID id, String kind) {
        jdbc.update("UPDATE delivery_dispatches SET failure_kind=?,retry_at=NULL WHERE delivery_id=?", kind, id);
    }

    private void release(UUID id, String kind, Instant retry) {
        jdbc.update(
                "UPDATE delivery_dispatches SET lease_token=NULL,started_at=NULL,failure_kind=?,retry_at=? WHERE delivery_id=?",
                kind,
                retry == null ? null : Timestamp.from(retry),
                id);
    }

    public boolean reserveLookup() {
        return reserveProvider(clock.instant());
    }

    private boolean reserveProvider(Instant now) {
        return providerLimits.reserve(provider.name(), now);
    }

    private void accept(LetterDelivery delivery, String messageId, Instant at) {
        var row = dispatch(delivery.getId()).getFirst();
        if (messageId == null || messageId.length() > 200)
            throw new IllegalArgumentException("Invalid provider message ID");
        if (row.get("provider_message_id") != null
                && !row.get("provider_message_id").equals(messageId))
            throw new EmailProblem(409, "MESSAGE_ID_CONFLICT");
        delivery.accepted(at);
        jdbc.update(
                "UPDATE delivery_dispatches SET provider_message_id=?,lease_token=NULL,started_at=NULL,failure_kind=NULL,retry_at=NULL WHERE delivery_id=?",
                messageId,
                delivery.getId());
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void event(String eventId, String messageId, String type, Instant at, boolean hardBounce, UUID correlation) {
        // 수신 기록을 먼저 커밋합니다. 사용자 잠금을 기다리는 동안 이벤트 행 잠금을 보유하지 않습니다.
        eventTransactions.executeWithoutResult(transaction -> jdbc.update(
                "INSERT INTO email_provider_events(provider,event_id,message_id,event_type,event_at,hard_bounce,correlation_id) VALUES('resend',?,?,?,?,?,?) ON CONFLICT DO NOTHING",
                eventId,
                messageId,
                type,
                Timestamp.from(at),
                hardBounce,
                correlation));
        eventTransactions.executeWithoutResult(transaction -> {
            var matches = jdbc.queryForList(
                    "SELECT delivery_id FROM delivery_dispatches WHERE provider='resend' AND provider_message_id=?",
                    UUID.class,
                    messageId);
            if (matches.isEmpty() && correlation != null)
                matches = jdbc.queryForList(
                        "SELECT delivery_id FROM delivery_dispatches WHERE provider='resend' AND delivery_id=? AND first_attempt_at IS NOT NULL AND (provider_message_id IS NULL OR provider_message_id=?)",
                        UUID.class,
                        correlation,
                        messageId);
            if (!matches.isEmpty())
                eventDelivery(matches.getFirst()).ifPresent(delivery -> applyPending(delivery, messageId));
        });
    }

    public DispatchInfo replayPending(DispatchInfo previous) {
        // HTTP 접수 결과 커밋과 Webhook 수신이 겹치면 서로의 미커밋 행을 못 볼 수 있습니다.
        // 접수 커밋 뒤 한 번 더 적용하여 태그 없는 이벤트도 놓치지 않습니다.
        var delivery = eventDelivery(previous.deliveryId());
        if (delivery.isEmpty()) return previous; // 접수 직후 탈퇴했다면 계정을 복구하지 않습니다.
        var row = dispatch(previous.deliveryId()).getFirst();
        String messageId = (String) row.get("provider_message_id");
        if (messageId == null && row.get("first_attempt_at") != null) {
            // HTTP 결과를 잃어도 이미 검증·저장한 Delivery 태그는 접수 증거를 연결할 수 있습니다.
            var messages = jdbc.queryForList(
                    "SELECT message_id FROM email_provider_events WHERE provider=? AND correlation_id=? AND processed_at IS NULL ORDER BY event_at,event_id LIMIT 1",
                    String.class,
                    row.get("provider"),
                    previous.deliveryId());
            if (!messages.isEmpty()) messageId = messages.getFirst();
        }
        if (messageId != null) applyPending(delivery.get(), messageId);
        return info(previous.deliveryId());
    }

    private Optional<LetterDelivery> eventDelivery(UUID id) {
        var owner = deliveries.findOwnerId(id);
        if (owner.isEmpty() || users.lockById(owner.get()).isEmpty()) return Optional.empty();
        return deliveries.findById(id);
    }

    private void applyPending(LetterDelivery delivery, String messageId) {
        var events = jdbc.queryForList(
                "SELECT * FROM email_provider_events WHERE provider=? AND message_id=? AND processed_at IS NULL ORDER BY event_at,event_id",
                dispatch(delivery.getId()).getFirst().get("provider"),
                messageId);
        for (var event : events) {
            String type = (String) event.get("event_type");
            Instant at = instant(event.get("event_at"));
            String outcome =
                    switch (type) {
                        case "email.sent" -> "NONE";
                        case "email.delivered" -> "DELIVERED";
                        case "email.delivery_delayed" -> "DELAYED";
                        case "email.bounced" -> Boolean.TRUE.equals(event.get("hard_bounce")) ? "BOUNCED" : "DELAYED";
                        case "email.complained" -> "COMPLAINED";
                        case "email.failed" -> "FAILED";
                        case "email.suppressed" -> "SUPPRESSED";
                        default -> null;
                    };
            if (outcome != null) {
                accept(delivery, messageId, at);
                applyOutcome(delivery, outcome, at, Boolean.TRUE.equals(event.get("hard_bounce")));
            }
            jdbc.update(
                    "UPDATE email_provider_events SET delivery_id=?,processed_at=? WHERE provider=? AND event_id=?",
                    delivery.getId(),
                    Timestamp.from(clock.instant()),
                    event.get("provider"),
                    event.get("event_id"));
        }
    }

    private void applyOutcome(LetterDelivery delivery, String outcome, Instant at, boolean hardBounce) {
        var ranks = List.of("NONE", "DELAYED", "DELIVERED", "FAILED", "BOUNCED", "SUPPRESSED", "COMPLAINED");
        var row = dispatch(delivery.getId()).getFirst();
        if (ranks.indexOf(outcome) > ranks.indexOf(row.get("outcome"))
                || (outcome.equals(row.get("outcome"))
                        && row.get("outcome_at") != null
                        && at.isAfter(instant(row.get("outcome_at"))))) {
            jdbc.update(
                    "UPDATE delivery_dispatches SET outcome=?,outcome_at=? WHERE delivery_id=?",
                    outcome,
                    Timestamp.from(at),
                    delivery.getId());
        }
        if ((outcome.equals("BOUNCED") && hardBounce) || outcome.equals("COMPLAINED") || outcome.equals("SUPPRESSED")) {
            recipients.suppress(delivery.getUser().getEmail(), outcome);
            subscriptions.findByUserId(delivery.getUser().getId()).ifPresent(Subscription::pause);
            jdbc.update(
                    "INSERT INTO email_suppressions(user_id,reason,created_at) VALUES(?,?,?) ON CONFLICT(user_id) DO UPDATE SET reason=CASE WHEN email_suppressions.reason='COMPLAINED' THEN email_suppressions.reason ELSE EXCLUDED.reason END",
                    delivery.getUser().getId(),
                    outcome,
                    Timestamp.from(at));
        }
    }

    public DispatchInfo reconcile(UUID id, ProviderResult result) {
        var delivery = locked(id);
        var row = dispatch(id).getFirst();
        if (result.code().equals("RATE_LIMITED")) {
            Duration wait = result.retryAfter().compareTo(Duration.ofMinutes(1)) >= 0
                    ? result.retryAfter()
                    : Duration.ofMinutes(1);
            jdbc.update(
                    "UPDATE email_provider_limits SET next_allowed_at=GREATEST(next_allowed_at,?) WHERE provider=?",
                    Timestamp.from(clock.instant().plus(wait)),
                    provider.name());
        }
        if (result.kind() == ProviderResult.Kind.ACCEPTED
                && result.messageId().equals(row.get("provider_message_id"))) {
            accept(delivery, result.messageId(), clock.instant());
            applyPending(delivery, result.messageId());
            applyOutcome(delivery, result.outcome(), clock.instant(), true);
        }
        return info(id);
    }

    @Transactional(readOnly = true)
    public DispatchInfo info(UUID id) {
        var delivery = deliveries.findById(id).orElseThrow(() -> new EmailProblem(404, "DELIVERY_NOT_FOUND"));
        var rows = dispatch(id);
        if (rows.isEmpty())
            return new DispatchInfo(
                    id, provider.name(), null, delivery.getStatus().name(), null, null, "NONE");
        var row = rows.getFirst();
        return new DispatchInfo(
                id,
                (String) row.get("provider"),
                (String) row.get("provider_message_id"),
                delivery.getStatus().name(),
                (String) row.get("failure_kind"),
                instant(row.get("retry_at")),
                (String) row.get("outcome"));
    }

    public void unsubscribe(UUID deliveryId) {
        var delivery = locked(deliveryId);
        if (dispatch(deliveryId).isEmpty()) throw new EmailProblem(400, "INVALID_UNSUBSCRIBE_LINK");
        subscriptions.findByUserId(delivery.getUser().getId()).ifPresent(Subscription::pause);
    }

    private LetterDelivery locked(UUID id) {
        UUID userId = deliveries.findOwnerId(id).orElseThrow(() -> new EmailProblem(404, "DELIVERY_NOT_FOUND"));
        users.lockById(userId).orElseThrow(() -> new EmailProblem(404, "USER_NOT_FOUND"));
        return deliveries.findById(id).orElseThrow();
    }

    private List<Map<String, Object>> dispatch(UUID id) {
        return jdbc.queryForList("SELECT * FROM delivery_dispatches WHERE delivery_id=?", id);
    }

    private Instant instant(Object value) {
        return value == null ? null : ((Timestamp) value).toInstant();
    }
}

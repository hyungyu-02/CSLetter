package dev.csletter.delivery;

import dev.csletter.email.*;
import java.time.*;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 수동 호출·스케줄러가 공유하는 호출 경계. Provider 호출을 DB 트랜잭션 밖에서 수행합니다. */
@Service
public class LetterDispatchService {
    private final DeliveryService delivery;
    private final DispatchStore store;
    private final LetterMailProvider provider;
    private final Clock clock;
    private final Environment environment;
    private final JdbcTemplate jdbc;
    private final MailProviderLimits limits;

    public LetterDispatchService(
            DeliveryService delivery,
            DispatchStore store,
            LetterMailProvider provider,
            Clock clock,
            Environment environment,
            JdbcTemplate jdbc,
            MailProviderLimits limits) {
        this.delivery = delivery;
        this.store = store;
        this.provider = provider;
        this.clock = clock;
        this.environment = environment;
        this.jdbc = jdbc;
        this.limits = limits;
    }

    public Optional<DispatchStore.DispatchInfo> sendDue(UUID userId, Instant slot) {
        if (provider.name().equals("disabled")) return Optional.empty();
        return delivery.prepareDueDelivery(userId, slot).map(plan -> dispatch(plan.deliveryId(), true));
    }

    public Optional<DispatchStore.DispatchInfo> sendManual(UUID userId) {
        if (!environment.matchesProfiles("local | test")
                || environment.matchesProfiles("prod")
                || !provider.name().equals("mailpit")
                || jdbc.queryForObject(
                                "SELECT count(*) FROM development_mail_users WHERE user_id=?", Integer.class, userId)
                        != 1) {
            throw new EmailProblem(403, "DEVELOPMENT_FIXTURE_REQUIRED");
        }
        return delivery.prepareManualDelivery(userId, clock.instant()).map(plan -> dispatch(plan.deliveryId(), false));
    }

    public DispatchStore.DispatchInfo retry(UUID deliveryId) {
        return provider.name().equals("disabled") ? store.info(deliveryId) : dispatch(deliveryId, false);
    }
    /** 관리자 재발송. 자동 재시도가 끝난 발송도 다시 시도합니다. */
    public DispatchStore.DispatchInfo resend(UUID deliveryId) {
        if (provider.name().equals("disabled")) throw new EmailProblem(503, "PROVIDER_DISABLED");
        store.restartManually(deliveryId);
        return dispatch(deliveryId, false);
    }
    /** 아직 Provider 요청을 시작하지 않은 예약 Delivery는 최신 구독 슬롯을 다시 검사합니다. */
    public DispatchStore.DispatchInfo recover(UUID deliveryId) {
        boolean unstarted = jdbc.queryForObject(
                "SELECT NOT EXISTS(SELECT 1 FROM delivery_dispatches WHERE delivery_id=? AND first_attempt_at IS NOT NULL)",
                Boolean.class,
                deliveryId);
        return provider.name().equals("disabled") ? store.info(deliveryId) : dispatch(deliveryId, unstarted);
    }

    public DispatchStore.DispatchInfo reconcile(UUID deliveryId) {
        var info = store.info(deliveryId);
        if (info.messageId() == null || !info.provider().equals(provider.name()) || !store.reserveLookup()) return info;
        return store.reconcile(deliveryId, provider.lookup(info.messageId()));
    }

    private DispatchStore.DispatchInfo dispatch(UUID id, boolean scheduled) {
        limits.awaitTurn(provider.name(), clock); // 사용자 행을 잠그기 전에 기다립니다.
        var attempt = store.claim(id, scheduled);
        if (attempt.isEmpty()) return store.info(id);
        ProviderResult result;
        try {
            result = provider.send(attempt.get().payload(), attempt.get().key());
        } catch (Exception exception) {
            result = ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "PROVIDER_RESULT_UNKNOWN");
        }
        var info = store.record(attempt.get(), result);
        return info.provider().equals("resend") && info.messageId() != null ? store.replayPending(info) : info;
    }
}

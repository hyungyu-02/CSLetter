package dev.csletter.delivery;

import dev.csletter.curriculum.*;
import dev.csletter.subscription.*;
import dev.csletter.user.*;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class DeliveryService {
    private final UserRepository users;
    private final SubscriptionRepository subscriptions;
    private final LetterDeliveryRepository deliveries;
    private final LetterRevisionRepository revisions;
    private final ProgressService progress;

    public DeliveryService(
            UserRepository users,
            SubscriptionRepository subscriptions,
            LetterDeliveryRepository deliveries,
            LetterRevisionRepository revisions,
            ProgressService progress) {
        this.users = users;
        this.subscriptions = subscriptions;
        this.deliveries = deliveries;
        this.revisions = revisions;
        this.progress = progress;
    }

    public Optional<DeliveryPlan> prepareDueDelivery(UUID userId, Instant slot) {
        User user = users.lockById(userId).orElseThrow(() -> new IllegalArgumentException("User not found"));
        var subscription = subscriptions.findByUserId(userId);
        if (subscription.isEmpty() || !subscription.get().isDueAt(slot)) return Optional.empty();
        return prepare(user, subscription.get(), slot, false);
    }

    /** 개발 Fixture 전용 진입점입니다. 호출자는 별도로 환경·계정 권한을 검증해야 합니다. */
    Optional<DeliveryPlan> prepareManualDelivery(UUID userId, Instant at) {
        User user = users.lockById(userId).orElseThrow(() -> new IllegalArgumentException("User not found"));
        var subscription = subscriptions.findByUserId(userId);
        if (subscription.isEmpty() || subscription.get().getStatus() != SubscriptionStatus.ACTIVE)
            return Optional.empty();
        return prepare(user, subscription.get(), at, true);
    }

    private Optional<DeliveryPlan> prepare(User user, Subscription subscription, Instant slot, boolean manual) {
        UUID userId = user.getId();
        var lastSlot = subscription.getLastDeliverySlot();
        if (lastSlot != null && slot.isBefore(lastSlot)) return Optional.empty();

        var sameSlot = deliveries.findByUserIdAndScheduledAt(userId, slot);
        if (sameSlot.isPresent()) {
            LetterDelivery delivery = sameSlot.get();
            return reusable(delivery) ? Optional.of(DeliveryPlan.from(delivery)) : Optional.empty();
        }
        var outstanding = deliveries.findOutstanding(userId, PageRequest.of(0, 1));
        if (!outstanding.isEmpty()) {
            LetterDelivery delivery = outstanding.getFirst();
            if (!reusable(delivery)) return Optional.empty();
            if (!manual) subscription.reserveSlot(slot);
            return Optional.of(DeliveryPlan.from(delivery));
        }
        // 재시도를 처리한 슬롯도 소비한 것으로 기억해 같은 슬롯에서 다음 Letter를 준비하지 않습니다.
        if (slot.equals(lastSlot)) return Optional.empty();
        return progress.nextLetter(userId).map(letter -> {
            var revision = revisions
                    .findFirstByLetterIdOrderByRevisionDesc(letter.getId())
                    .orElseThrow(() -> new IllegalStateException("Active Letter has no Revision"));
            var delivery = deliveries.saveAndFlush(new LetterDelivery(user, letter, revision, slot));
            if (!manual) subscription.reserveSlot(slot);
            return DeliveryPlan.from(delivery);
        });
    }

    /** 외부 발송 직전에 한 작업자만 PROCESSING 상태를 획득합니다. */
    public DeliveryPlan start(UUID deliveryId) {
        LetterDelivery delivery = locked(deliveryId);
        var subscription = subscriptions
                .findByUserId(delivery.getUser().getId())
                .orElseThrow(() -> new IllegalStateException("Subscription not found"));
        var slot = subscription.getLastDeliverySlot();
        if (slot == null || !subscription.isDueAt(slot) || delivery.getLetter().getStatus() != LetterStatus.ACTIVE) {
            throw new IllegalStateException("Subscription or Letter is inactive");
        }
        delivery.start();
        return DeliveryPlan.from(delivery);
    }

    public void markSent(UUID deliveryId, Instant at) {
        locked(deliveryId).sent(at);
    }

    public void markFailed(UUID deliveryId, String failureCode) {
        locked(deliveryId).fail(failureCode);
    }

    private LetterDelivery locked(UUID deliveryId) {
        UUID userId = deliveries
                .findOwnerId(deliveryId)
                .orElseThrow(() -> new IllegalArgumentException("Delivery not found"));
        users.lockById(userId).orElseThrow(() -> new IllegalArgumentException("User not found"));
        return deliveries.findById(deliveryId).orElseThrow(() -> new IllegalArgumentException("Delivery not found"));
    }

    private boolean reusable(LetterDelivery delivery) {
        return (delivery.getStatus() == DeliveryStatus.PENDING || delivery.getStatus() == DeliveryStatus.FAILED)
                && delivery.getLetter().getStatus() == LetterStatus.ACTIVE;
    }
}

package dev.csletter.delivery;

import java.util.UUID;

/** 트랜잭션 밖에서도 안전하게 사용할 수 있는 준비 결과입니다. 외부 API는 호출하지 않습니다. */
public record DeliveryPlan(
        UUID deliveryId,
        UUID letterId,
        UUID revisionId,
        int revision,
        String title,
        String contentMarkdown,
        DeliveryStatus status) {
    static DeliveryPlan from(LetterDelivery delivery) {
        var revision = delivery.getRevision();
        return new DeliveryPlan(
                delivery.getId(),
                delivery.getLetter().getId(),
                revision.getId(),
                revision.getRevision(),
                revision.getTitle(),
                revision.getContentMarkdown(),
                delivery.getStatus());
    }
}

package dev.csletter.subscription;

import java.time.*;
import java.util.*;

public record SubscriptionView(
        UUID id,
        SubscriptionStatus status,
        List<DayOfWeek> weekdays,
        String timeZone,
        LocalTime sendTime,
        Instant scheduleChangedAt) {
    static SubscriptionView from(Subscription subscription) {
        return new SubscriptionView(
                subscription.getId(),
                subscription.getStatus(),
                List.copyOf(subscription.getWeekdays()),
                Subscription.ZONE.getId(),
                Subscription.SEND_TIME,
                subscription.getScheduleChangedAt());
    }
}

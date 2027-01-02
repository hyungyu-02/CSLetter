package dev.csletter.subscription;

import dev.csletter.common.BaseEntity;
import jakarta.persistence.*;
import java.time.DayOfWeek;

@Entity
@Table(
        name = "subscription_schedules",
        uniqueConstraints =
                @UniqueConstraint(
                        name = "uk_schedule_weekday",
                        columnNames = {"subscription_id", "weekday"}))
public class SubscriptionSchedule extends BaseEntity {
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "subscription_id", nullable = false, updatable = false)
    private Subscription subscription;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10, updatable = false)
    private DayOfWeek weekday;

    protected SubscriptionSchedule() {}

    SubscriptionSchedule(Subscription subscription, DayOfWeek weekday) {
        this.subscription = subscription;
        this.weekday = weekday;
    }

    public DayOfWeek getWeekday() {
        return weekday;
    }
}

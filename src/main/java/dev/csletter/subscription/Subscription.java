package dev.csletter.subscription;

import dev.csletter.common.BaseEntity;
import dev.csletter.user.User;
import jakarta.persistence.*;
import java.time.*;
import java.util.*;

@Entity
@Table(
        name = "subscriptions",
        uniqueConstraints = @UniqueConstraint(name = "uk_subscription_user", columnNames = "user_id"))
public class Subscription extends BaseEntity {
    public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
    public static final LocalTime SEND_TIME = LocalTime.of(8, 0);

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private SubscriptionStatus status = SubscriptionStatus.ACTIVE;

    @Column(name = "schedule_changed_at", nullable = false)
    private Instant scheduleChangedAt;

    @Column(name = "last_delivery_slot")
    private Instant lastDeliverySlot;

    @OneToMany(mappedBy = "subscription", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<SubscriptionSchedule> schedules = new ArrayList<>();

    protected Subscription() {}

    public Subscription(User user, Set<DayOfWeek> weekdays, Instant configuredAt) {
        this.user = Objects.requireNonNull(user);
        changeWeekdays(weekdays, configuredAt);
    }

    public void changeWeekdays(Set<DayOfWeek> weekdays, Instant changedAt) {
        if (weekdays == null
                || weekdays.isEmpty()
                || weekdays.size() > 5
                || weekdays.stream().anyMatch(day -> day == null || day.getValue() > 5)) {
            throw new IllegalArgumentException("Select 1 to 5 weekdays from Monday through Friday");
        }
        Objects.requireNonNull(changedAt);
        // 같은 설정의 재요청은 시작 전 작업의 적용 시점을 밀어내지 않습니다.
        if (getWeekdays().equals(weekdays)) return;
        if (scheduleChangedAt != null && changedAt.isBefore(scheduleChangedAt)) {
            throw new IllegalArgumentException("Schedule change time cannot go backwards");
        }
        schedules.removeIf(schedule -> !weekdays.contains(schedule.getWeekday()));
        for (DayOfWeek day : weekdays) {
            if (schedules.stream().noneMatch(schedule -> schedule.getWeekday() == day)) {
                schedules.add(new SubscriptionSchedule(this, day));
            }
        }
        scheduleChangedAt = changedAt;
    }

    public void pause() {
        status = SubscriptionStatus.PAUSED;
    }

    public void resume(Instant resumedAt) {
        Objects.requireNonNull(resumedAt);
        if (status == SubscriptionStatus.PAUSED) {
            if (resumedAt.isBefore(scheduleChangedAt)) throw new IllegalArgumentException("Invalid resume time");
            status = SubscriptionStatus.ACTIVE;
            scheduleChangedAt = resumedAt;
        }
    }

    /** slot은 스케줄러가 전달할 예정 발송 시각입니다. 실제 실행 시각과 분리합니다. */
    public boolean isDueAt(Instant slot) {
        Objects.requireNonNull(slot);
        ZonedDateTime local = slot.atZone(ZONE);
        return status == SubscriptionStatus.ACTIVE
                && scheduleChangedAt.isBefore(slot)
                && local.toLocalTime().equals(SEND_TIME)
                && getWeekdays().contains(local.getDayOfWeek());
    }

    public SubscriptionStatus getStatus() {
        return status;
    }

    public Instant getScheduleChangedAt() {
        return scheduleChangedAt;
    }

    public Instant getLastDeliverySlot() {
        return lastDeliverySlot;
    }

    public void reserveSlot(Instant slot) {
        if (!isDueAt(slot) || (lastDeliverySlot != null && slot.isBefore(lastDeliverySlot))) {
            throw new IllegalStateException("Invalid delivery slot");
        }
        lastDeliverySlot = slot;
    }

    public User getUser() {
        return user;
    }

    public Set<DayOfWeek> getWeekdays() {
        EnumSet<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        schedules.forEach(schedule -> days.add(schedule.getWeekday()));
        return Collections.unmodifiableSet(days);
    }
}

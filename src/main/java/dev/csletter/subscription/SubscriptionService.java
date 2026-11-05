package dev.csletter.subscription;

import dev.csletter.user.UserRepository;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class SubscriptionService {
    private final UserRepository users;
    private final SubscriptionRepository subscriptions;
    private final Clock clock;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public SubscriptionService(UserRepository users, SubscriptionRepository subscriptions, Clock clock, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.users = users;
        this.subscriptions = subscriptions;
        this.clock = clock;
        this.jdbc=jdbc;
    }

    @Transactional(readOnly = true)
    public SubscriptionView get(UUID userId) {
        return SubscriptionView.from(required(userId));
    }

    public SubscriptionView create(UUID userId, List<DayOfWeek> days) {
        Set<DayOfWeek> selection = validateDays(days);
        var user = users.lockById(userId).orElseThrow(() -> new SubscriptionProblem(404, "USER_NOT_FOUND"));
        if (subscriptions.findByUserId(userId).isPresent()) {
            throw new SubscriptionProblem(409, "SUBSCRIPTION_ALREADY_EXISTS");
        }
        return SubscriptionView.from(subscriptions.saveAndFlush(new Subscription(user, selection, clock.instant())));
    }

    public SubscriptionView createConsented(UUID userId,List<DayOfWeek> days) {
        var view=create(userId,days);
        jdbc.update("UPDATE subscriptions SET consent_version=?,consented_at=? WHERE user_id=?",
                dev.csletter.auth.PrivacyNotice.VERSION,java.sql.Timestamp.from(clock.instant()),userId);
        return view;
    }

    public SubscriptionView updateSchedule(UUID userId, List<DayOfWeek> days) {
        Set<DayOfWeek> selection = validateDays(days);
        var subscription = locked(userId);
        subscription.changeWeekdays(selection, clock.instant());
        return SubscriptionView.from(subscription);
    }

    public SubscriptionView pauseSubscription(UUID userId) {
        var subscription = locked(userId);
        subscription.pause();
        return SubscriptionView.from(subscription);
    }

    public SubscriptionView resumeSubscription(UUID userId) {
        var subscription = locked(userId);
        subscription.resume(clock.instant());
        return SubscriptionView.from(subscription);
    }

    private Set<DayOfWeek> validateDays(List<DayOfWeek> days) {
        if (days == null || days.isEmpty() || days.size() > 5) throw invalidSchedule();
        var result = EnumSet.noneOf(DayOfWeek.class);
        for (var day : days) {
            if (day == null || day.getValue() > 5 || !result.add(day)) throw invalidSchedule();
        }
        return result;
    }

    private SubscriptionProblem invalidSchedule() {
        return new SubscriptionProblem(400, "INVALID_SUBSCRIPTION_SCHEDULE");
    }

    private Subscription required(UUID userId) {
        return subscriptions.findByUserId(userId)
                .orElseThrow(() -> new SubscriptionProblem(404, "SUBSCRIPTION_NOT_FOUND"));
    }

    public void pause(UUID userId) { locked(userId).pause(); }
    public void resume(UUID userId, Instant at) { locked(userId).resume(at); }
    public void changeWeekdays(UUID userId, Set<DayOfWeek> days, Instant at) {
        locked(userId).changeWeekdays(days, at);
    }

    @Transactional(readOnly = true)
    public boolean isDue(UUID userId, Instant slot) {
        return subscriptions.findByUserId(userId).map(subscription -> subscription.isDueAt(slot)).orElse(false);
    }

    private Subscription locked(UUID userId) {
        users.lockById(userId).orElseThrow(() -> new SubscriptionProblem(404, "USER_NOT_FOUND"));
        return required(userId);
    }
}

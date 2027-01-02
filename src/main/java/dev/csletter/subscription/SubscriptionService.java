package dev.csletter.subscription;

import dev.csletter.email.RecipientPolicy;
import dev.csletter.user.UserRepository;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class SubscriptionService {
    /** 새로 고르거나 바꿀 때의 상한. 제한 전에 4일 이상 고른 구독은 회원이 바꿀 때까지 그대로 보냅니다. */
    static final int MAX_WEEKDAYS = 3;

    private final UserRepository users;
    private final SubscriptionRepository subscriptions;
    private final Clock clock;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final RecipientPolicy recipients;

    public SubscriptionService(
            UserRepository users,
            SubscriptionRepository subscriptions,
            Clock clock,
            org.springframework.jdbc.core.JdbcTemplate jdbc,
            RecipientPolicy recipients) {
        this.users = users;
        this.subscriptions = subscriptions;
        this.clock = clock;
        this.jdbc = jdbc;
        this.recipients = recipients;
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

    public SubscriptionView createConsented(UUID userId, List<DayOfWeek> days) {
        requireReceivable(userId);
        var view = create(userId, days);
        jdbc.update(
                "UPDATE subscriptions SET consent_version=?,consented_at=? WHERE user_id=?",
                dev.csletter.auth.PrivacyNotice.VERSION,
                java.sql.Timestamp.from(clock.instant()),
                userId);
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
        requireReceivable(userId);
        subscription.resume(clock.instant());
        return SubscriptionView.from(subscription);
    }

    /** 반송·스팸 신고로 발송이 막힌 주소는 재개해도 메일이 가지 않으므로, 받는 것처럼 보이지 않게 거절합니다. */
    private void requireReceivable(UUID userId) {
        boolean blocked =
                jdbc.queryForObject("SELECT count(*) FROM email_suppressions WHERE user_id=?", Integer.class, userId)
                                > 0
                        || users.findById(userId)
                                .filter(user -> recipients.blocked(user.getEmail()))
                                .isPresent();
        if (blocked) throw new SubscriptionProblem(409, "RECIPIENT_BLOCKED");
    }

    private Set<DayOfWeek> validateDays(List<DayOfWeek> days) {
        if (days == null || days.isEmpty() || days.size() > MAX_WEEKDAYS) throw invalidSchedule();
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
        return subscriptions
                .findByUserId(userId)
                .orElseThrow(() -> new SubscriptionProblem(404, "SUBSCRIPTION_NOT_FOUND"));
    }

    public void pause(UUID userId) {
        locked(userId).pause();
    }

    public void resume(UUID userId, Instant at) {
        locked(userId).resume(at);
    }

    public void changeWeekdays(UUID userId, Set<DayOfWeek> days, Instant at) {
        locked(userId).changeWeekdays(days, at);
    }

    @Transactional(readOnly = true)
    public boolean isDue(UUID userId, Instant slot) {
        return subscriptions
                .findByUserId(userId)
                .map(subscription -> subscription.isDueAt(slot))
                .orElse(false);
    }

    private Subscription locked(UUID userId) {
        users.lockById(userId).orElseThrow(() -> new SubscriptionProblem(404, "USER_NOT_FOUND"));
        return required(userId);
    }
}

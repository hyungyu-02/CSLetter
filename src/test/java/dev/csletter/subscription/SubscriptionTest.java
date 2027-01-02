package dev.csletter.subscription;

import static org.assertj.core.api.Assertions.*;

import dev.csletter.user.User;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class SubscriptionTest {
    private static final Instant MONDAY = Instant.parse("2026-10-11T23:00:00Z"); // 월요일 08:00 KST

    @Test
    void firstSelectedSlotMustBeStrictlyAfterConfiguration() {
        var subscription = new Subscription(new User("hello@example.com"), Set.of(DayOfWeek.MONDAY), MONDAY);
        assertThat(subscription.isDueAt(MONDAY)).isFalse();
        assertThat(subscription.isDueAt(MONDAY.plus(Duration.ofDays(7)))).isTrue();
    }

    @Test
    void usesKoreanWeekdayAndExactlyEightAm() {
        var subscription =
                new Subscription(new User("hello@example.com"), Set.of(DayOfWeek.MONDAY), MONDAY.minusSeconds(1));
        assertThat(subscription.isDueAt(MONDAY)).isTrue();
        assertThat(subscription.isDueAt(MONDAY.minusSeconds(1))).isFalse();
        assertThat(subscription.isDueAt(MONDAY.plusSeconds(1))).isFalse();
        assertThat(subscription.isDueAt(MONDAY.plus(Duration.ofDays(1)))).isFalse();
    }

    @Test
    void pausePreservesDaysAndResumeUsesFutureSlot() {
        var subscription =
                new Subscription(new User("hello@example.com"), Set.of(DayOfWeek.MONDAY), MONDAY.minusSeconds(1));
        subscription.pause();
        assertThat(subscription.isDueAt(MONDAY)).isFalse();
        assertThat(subscription.getWeekdays()).containsExactly(DayOfWeek.MONDAY);
        subscription.resume(MONDAY);
        assertThat(subscription.isDueAt(MONDAY)).isFalse();
        assertThat(subscription.isDueAt(MONDAY.plus(Duration.ofDays(7)))).isTrue();
    }

    @Test
    void rejectsEmptyWeekendAndNullDays() {
        var user = new User("hello@example.com");
        assertThatIllegalArgumentException().isThrownBy(() -> new Subscription(user, Set.of(), MONDAY));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new Subscription(user, Set.of(DayOfWeek.SATURDAY), MONDAY));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new Subscription(user, new HashSet<>(Arrays.asList((DayOfWeek) null)), MONDAY));
    }

    @Test
    void weekdayChangesApplyToFutureSlots() {
        var subscription =
                new Subscription(new User("hello@example.com"), Set.of(DayOfWeek.MONDAY), MONDAY.minusSeconds(1));
        subscription.changeWeekdays(Set.of(DayOfWeek.TUESDAY), MONDAY);
        assertThat(subscription.isDueAt(MONDAY)).isFalse();
        assertThat(subscription.isDueAt(MONDAY.plus(Duration.ofDays(1)))).isTrue();
    }

    @Test
    void publicHolidaysAreNotExcluded() {
        var holiday = Instant.parse("2026-10-08T23:00:00Z"); // 한글날 금요일 08:00 KST
        var subscription =
                new Subscription(new User("hello@example.com"), Set.of(DayOfWeek.FRIDAY), holiday.minusSeconds(1));
        assertThat(subscription.isDueAt(holiday)).isTrue();
    }

    @Test
    void emailIsNormalized() {
        assertThat(new User("  Student@Example.COM  ").getEmail()).isEqualTo("student@example.com");
        assertThatIllegalArgumentException().isThrownBy(() -> new User("invalid"));
    }
}

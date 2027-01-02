package dev.csletter.scheduler;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;

class SlotAdmissionTest {
    static final Instant THU08 = Instant.parse("2026-12-09T23:00:00Z"); // 2026-12-10(목) 08:00 KST
    static final Instant THU02 = Instant.parse("2026-12-09T17:00:00Z"); // 2026-12-10(목) 02:00 KST

    @ParameterizedTest
    @ValueSource(strings = {"PT-2M", "PT-0.36S", "PT0S", "PT29M59S"})
    void insideWindowMapsToTodaysSlot(Duration offset) {
        assertThat(ScheduledJobStore.admissibleSlot("DELIVERY", THU08.plus(offset)))
                .contains(THU08);
        assertThat(ScheduledJobStore.admissibleSlot("GENERATION", THU02.plus(offset)))
                .contains(THU02);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT-2M-0.001S", "PT30M", "PT2H"})
    void outsideWindowIsRejected(Duration offset) {
        assertThat(ScheduledJobStore.admissibleSlot("DELIVERY", THU08.plus(offset)))
                .isEmpty();
    }

    @Test
    void saturdayAdmitsOnlyGenerationAndSundayNothing() {
        Instant sat02 = THU02.plus(Duration.ofDays(2)), sun02 = THU02.plus(Duration.ofDays(3));
        assertThat(ScheduledJobStore.admissibleSlot("GENERATION", sat02)).contains(sat02);
        assertThat(ScheduledJobStore.admissibleSlot("GENERATION", sun02)).isEmpty();
        assertThat(ScheduledJobStore.admissibleSlot("DELIVERY", THU08.plus(Duration.ofDays(3))))
                .isEmpty();
        Instant sat08 = THU08.plus(Duration.ofDays(2));
        assertThat(ScheduledJobStore.admissibleSlot("DELIVERY", sat08)).isEmpty();
        assertThat(ScheduledJobStore.admissibleSlot("DELIVERY", sat08.minusMillis(360)))
                .isEmpty();
        // 월요일 08:00 직전의 이른 호출은 월요일 슬롯입니다.
        Instant mon08 = THU08.plus(Duration.ofDays(4));
        assertThat(ScheduledJobStore.admissibleSlot("DELIVERY", mon08.minusMillis(360)))
                .contains(mon08);
    }

    @Test
    void catchUpFollowsEachJobSwitch() {
        var service = mock(AutomationService.class);
        new AutomationScheduler(
                        new SchedulerProperties(
                                new SchedulerProperties.Switch(false),
                                new SchedulerProperties.Switch(true),
                                new SchedulerProperties.Recovery(true, 30000)),
                        service)
                .recover();
        verify(service, never()).catchUpGeneration();
        verify(service).catchUpDelivery();
        verify(service).recover();
        var disabled = mock(AutomationService.class);
        new AutomationScheduler(new SchedulerProperties(null, null, null), disabled).recover();
        verifyNoInteractions(disabled);
    }
}

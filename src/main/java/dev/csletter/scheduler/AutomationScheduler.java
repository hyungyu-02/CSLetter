package dev.csletter.scheduler;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AutomationScheduler {
    private final SchedulerProperties properties;
    private final AutomationService service;

    public AutomationScheduler(SchedulerProperties properties, AutomationService service) {
        this.properties = properties;
        this.service = service;
    }
    /** 발송은 평일만 합니다. 토요일에도 만들어 실패한 날을 메울 레터를 쌓아 둡니다. */
    @Scheduled(cron = "0 0 2 * * MON-SAT", zone = "Asia/Seoul")
    public void generate() {
        if (properties.generation().enabled()) service.generation();
    }

    @Scheduled(cron = "0 0 8 * * MON-FRI", zone = "Asia/Seoul")
    public void deliver() {
        if (properties.delivery().enabled()) service.delivery();
    }

    @Scheduled(
            fixedDelayString = "${csletter.scheduler.recovery.interval-millis:30000}",
            initialDelayString = "${csletter.scheduler.recovery.interval-millis:30000}")
    public void recover() {
        // 따라잡기는 각 작업의 스위치를 따릅니다. 발송을 꺼 두었으면 복구 주기가 대신 발송하지 않습니다.
        if (properties.generation().enabled()) service.catchUpGeneration();
        if (properties.delivery().enabled()) service.catchUpDelivery();
        if (properties.recovery().enabled()) service.recover();
    }
}

package dev.csletter.scheduler;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class AutomationScheduler {
    private final SchedulerProperties properties;
    private final AutomationService service;
    public AutomationScheduler(SchedulerProperties properties,AutomationService service){this.properties=properties;this.service=service;}
    @Scheduled(cron="0 0 2 * * MON-FRI",zone="Asia/Seoul")
    public void generate(){if(properties.generation().enabled())service.generation();}
    @Scheduled(cron="0 0 8 * * MON-FRI",zone="Asia/Seoul")
    public void deliver(){if(properties.delivery().enabled())service.delivery();}
    @Scheduled(fixedDelayString="${csletter.scheduler.recovery.interval-millis:30000}",initialDelayString="${csletter.scheduler.recovery.interval-millis:30000}")
    public void recover(){
        // 따라잡기는 각 작업의 스위치를 따릅니다. 발송을 꺼 두었으면 복구 주기가 대신 발송하지 않습니다.
        if(properties.generation().enabled())service.catchUpGeneration();
        if(properties.delivery().enabled())service.catchUpDelivery();
        if(properties.recovery().enabled())service.recover();
    }
}

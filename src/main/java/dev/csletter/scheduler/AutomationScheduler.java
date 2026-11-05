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
    public void recover(){if(properties.recovery().enabled())service.recover();}
}

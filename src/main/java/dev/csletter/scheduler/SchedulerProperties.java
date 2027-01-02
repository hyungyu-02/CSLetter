package dev.csletter.scheduler;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("csletter.scheduler")
public record SchedulerProperties(Switch generation, Switch delivery, Recovery recovery) {
    public SchedulerProperties {
        generation = generation == null ? new Switch(false) : generation;
        delivery = delivery == null ? new Switch(false) : delivery;
        recovery = recovery == null ? new Recovery(false, 30000) : recovery;
        if (recovery.intervalMillis() < 1000 || recovery.intervalMillis() > 3600000)
            throw new IllegalArgumentException("Scheduler recovery interval must be 1000..3600000 ms");
    }

    public record Switch(boolean enabled) {}

    public record Recovery(boolean enabled, long intervalMillis) {}
}

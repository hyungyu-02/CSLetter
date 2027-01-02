package dev.csletter.scheduler;

import dev.csletter.email.*;
import dev.csletter.generation.*;
import io.micrometer.core.instrument.*;
import java.util.*;
import org.slf4j.*;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(SchedulerProperties.class)
public class SchedulerConfig {
    private static final Logger log = LoggerFactory.getLogger(SchedulerConfig.class);

    @Bean
    ApplicationRunner validateAutomation(
            SchedulerProperties p, LlmProvider llm, LetterMailProvider mail, Environment env) {
        validate(p, llm, mail, env);
        return args -> log.info(
                "Automation generation={} delivery={} recovery={} llm={} mail={}",
                p.generation().enabled(),
                p.delivery().enabled(),
                p.recovery().enabled(),
                llm.name(),
                mail.name());
    }

    static void validate(SchedulerProperties p, LlmProvider llm, LetterMailProvider mail, Environment env) {
        boolean gen = p.generation().enabled(),
                send = p.delivery().enabled(),
                recovery = p.recovery().enabled();
        if (gen && llm.name().equals("disabled")
                || send && mail.name().equals("disabled")
                || recovery && llm.name().equals("disabled") && mail.name().equals("disabled"))
            throw new IllegalStateException("Enabled automation requires configured providers");
        if (!(gen || send || recovery)) return;
        boolean useGen = gen || recovery && !llm.name().equals("disabled"),
                useMail = send || recovery && !mail.name().equals("disabled");
        if (env.matchesProfiles("prod")
                && (useGen && !(llm instanceof OpenAiLlmProvider) || useMail && !(mail instanceof ResendMailProvider)))
            throw new IllegalStateException("Production automation requires real configured providers");
        if (env.matchesProfiles("local")
                && (useGen && !llm.name().equals("fake")
                        || useMail && !mail.name().equals("mailpit")))
            throw new IllegalStateException("Local automation requires Fake LLM / Mailpit");
        if (env.matchesProfiles("test")
                && (useGen && llm instanceof OpenAiLlmProvider || useMail && mail instanceof ResendMailProvider))
            throw new IllegalStateException("Test automation cannot use paid providers");
    }

    @Bean
    Object automationMetrics(MeterRegistry registry, JdbcTemplate jdbc, AutomationService service) {
        var queries = new LinkedHashMap<String, String>();
        queries.put("runs.pending", "SELECT count(*) FROM scheduled_job_runs WHERE status='RUNNING'");
        queries.put("targets.pending", "SELECT count(*) FROM scheduled_delivery_targets WHERE status='PENDING'");
        queries.put(
                "targets.failed",
                "SELECT count(*) FROM scheduled_delivery_targets WHERE result_code IN ('FAILED','DB_OR_DISPATCH_ERROR')");
        queries.put("generation.succeeded", "SELECT count(*) FROM topic_generation_jobs WHERE status='SUCCEEDED'");
        queries.put(
                "generation.failed", "SELECT count(*) FROM generation_attempts WHERE status IN ('FAILED','ABANDONED')");
        queries.put(
                "generation.waiting",
                "SELECT count(*) FROM topic_generation_jobs WHERE status IN ('WAITING','DEFERRED','PROCESSING')");
        queries.put("delivery.accepted", "SELECT count(*) FROM letter_deliveries WHERE status='SENT'");
        queries.put("delivery.failed", "SELECT count(*) FROM letter_deliveries WHERE status='FAILED'");
        queries.put(
                "delivery.waiting",
                "SELECT count(*) FROM letter_deliveries d LEFT JOIN delivery_dispatches x ON x.delivery_id=d.id WHERE d.status<>'SENT' AND (x.failure_kind IS NULL OR x.failure_kind IN ('RETRYABLE','UNKNOWN'))");
        queries.put("delivery.review", "SELECT count(*) FROM delivery_dispatches WHERE failure_kind='REVIEW'");
        for (String role : List.of("GENERATION", "DELIVERY"))
            queries.put(
                    role.toLowerCase() + ".last.run",
                    "SELECT COALESCE(EXTRACT(EPOCH FROM MAX(started_at)),0) FROM scheduled_job_runs WHERE kind='" + role
                            + "'");
        queries.forEach((name, sql) -> Gauge.builder("csletter.automation." + name, jdbc, db -> {
                    try {
                        return db.queryForObject(sql, Double.class);
                    } catch (Exception failure) {
                        return Double.NaN;
                    }
                })
                .register(registry));
        Gauge.builder(
                        "csletter.automation.failure",
                        service,
                        s -> s.lastFailure().equals("NONE") ? 0 : 1)
                .register(registry);
        return new Object();
    }
}

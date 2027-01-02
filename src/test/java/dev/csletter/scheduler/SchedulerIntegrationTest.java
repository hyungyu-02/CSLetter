package dev.csletter.scheduler;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.curriculum.*;
import dev.csletter.delivery.*;
import dev.csletter.email.*;
import dev.csletter.generation.*;
import dev.csletter.subscription.*;
import dev.csletter.user.*;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.*;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
        properties = {
            "csletter.email.min-interval-millis=0",
            "csletter.email.link-secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Import(SchedulerIntegrationTest.Config.class)
class SchedulerIntegrationTest {
    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17");

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", pg::getJdbcUrl);
        r.add("spring.datasource.username", pg::getUsername);
        r.add("spring.datasource.password", pg::getPassword);
    }

    @Autowired
    org.springframework.test.web.servlet.MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AutomationService automation;

    @Autowired
    AutomationScheduler scheduler;

    @Autowired
    ScheduledJobStore jobs;

    @Autowired
    GenerationStore genStore;

    @Autowired
    LetterGenerationService generation;

    @Autowired
    LetterDispatchService dispatch;

    @Autowired
    DispatchStore dispatchStore;

    @Autowired
    DeliveryService deliveries;

    @Autowired
    SubscriptionService subscription;

    @Autowired
    UserRepository users;

    @Autowired
    TopicRepository topics;

    @Autowired
    LetterRepository letters;

    @Autowired
    CurriculumService curriculum;

    @Autowired
    MutableClock clock;

    @Autowired
    FakeMail mail;

    @Autowired
    ScriptedLlm llm;

    @Autowired
    MeterRegistry meters;

    @MockitoBean(name = "sourceRetriever")
    SourceRetriever source;

    static final Instant MON02 = Instant.parse("2026-10-11T17:00:00Z"), MON08 = Instant.parse("2026-10-11T23:00:00Z");

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_suppressions, email_provider_events, delivery_dispatches, email_provider_limits, development_mail_users, auth_tokens, auth_rate_limits, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users");
        clock.now.set(MON02);
        mail.reset();
        llm.reset();
        when(source.retrieve(any())).thenAnswer(c -> new FixtureSourceRetriever(clock).retrieve(c.getArgument(0)));
    }

    UUID topic(long order, boolean sourced) {
        var t = topics.saveAndFlush(new Topic("Java·JVM", "Deque 질문 " + order, order));
        if (sourced) genStore.addSource(t.getId(), DevelopmentGenerationFixture.SOURCE, "deque-v1");
        return t.getId();
    }

    UUID letter(long order) {
        UUID t = topic(order, false);
        return curriculum.publish(t, "질문 " + order, "## 설명\nDeque 학습 내용").getId();
    }

    UUID user(DayOfWeek... days) {
        clock.now.set(MON02);
        var u = users.saveAndFlush(new User(UUID.randomUUID() + "@example.com"));
        jdbc.update("UPDATE users SET email_verified_at=? WHERE id=?", Timestamp.from(MON02), u.getId());
        subscription.create(u.getId(), List.of(days));
        return u.getId();
    }

    long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    void at(Instant time) {
        clock.now.set(time);
    }

    String genState(UUID id) {
        return jdbc.queryForObject("SELECT status FROM topic_generation_jobs WHERE topic_id=?", String.class, id);
    }

    UUID deliveryId(UUID user) {
        return jdbc.queryForObject(
                "SELECT id FROM letter_deliveries WHERE user_id=? ORDER BY scheduled_at DESC LIMIT 1",
                UUID.class,
                user);
    }

    void generationFailure() {
        llm.handler = r -> {
            throw new GenerationFailure("LLM_TIMEOUT", true);
        };
    }

    @Test
    void monday0200CreatesOnlyOneLetterAndRepeatedSlotDoesNotCreateNext() {
        topic(1000, true);
        topic(2000, true);
        automation.generation();
        automation.generation();
        assertThat(count("letters")).isEqualTo(1);
        assertThat(count("scheduled_job_runs")).isEqualTo(1);
        assertThat(llm.calls).hasSize(2);
    }

    @Test
    void saturdayGeneratesButDoesNotDeliver() {
        topic(1000, true);
        letter(2000);
        user(DayOfWeek.FRIDAY);
        at(Instant.parse("2026-10-16T17:00:00Z"));
        automation.generation();
        assertThat(count("letters")).isEqualTo(2);
        at(Instant.parse("2026-10-16T23:00:00Z"));
        automation.delivery();
        automation.catchUpDelivery();
        assertThat(count("letter_deliveries")).isZero();
        assertThat(jdbc.queryForList("SELECT kind FROM scheduled_job_runs", String.class))
                .containsExactly("GENERATION");
    }

    @Test
    void sundayHasNoNewGeneration() {
        topic(1000, true);
        at(Instant.parse("2026-10-17T17:00:00Z"));
        automation.generation();
        assertThat(count("scheduled_job_runs")).isZero();
        assertThat(llm.calls).isEmpty();
    }

    @Test
    void lateStartupNeverCreatesMissedSlots() {
        topic(1000, true);
        letter(2000);
        user(DayOfWeek.MONDAY);
        at(MON08.plusSeconds(3600));
        automation.generation();
        automation.delivery();
        automation.recover();
        assertThat(count("scheduled_job_runs")).isZero();
        assertThat(count("letter_deliveries")).isZero();
    }

    @Test
    void notOutsideAdmissionWindow() {
        topic(1000, true);
        at(MON02.minus(ScheduledJobStore.EARLY_TOLERANCE).minusSeconds(1));
        automation.generation();
        at(MON02.plus(ScheduledJobStore.LATE_GRACE));
        automation.generation();
        automation.catchUpGeneration();
        assertThat(count("scheduled_job_runs")).isZero();
    }
    // 2026-12-10 사고 재현: 호스트 시계가 0.36초 뒤로 보정돼 08:00 크론이 07:59:59.640에 불렸습니다.
    @Test
    void earlyCronTriggerReservesSlotAndDeliversOnceAtSlot() {
        letter(1000);
        user(DayOfWeek.MONDAY);
        at(MON08.minusMillis(360));
        automation.delivery();
        assertThat(count("scheduled_job_runs")).isEqualTo(1);
        assertThat(mail.keys).isEmpty();
        assertThat(jdbc.queryForObject("SELECT started_at FROM scheduled_job_runs", Timestamp.class)
                        .toInstant())
                .isEqualTo(MON08);
        at(MON08.minusMillis(100));
        automation.recover();
        assertThat(mail.keys).isEmpty();
        at(MON08.plusSeconds(10));
        automation.recover();
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
        assertThat(count("letter_deliveries")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_job_runs", String.class))
                .isEqualTo("TARGETS_ASSESSED");
    }

    @Test
    void earlyGenerationTriggerRunsAtSlot() {
        topic(1000, true);
        at(MON02.minusMillis(360));
        automation.generation();
        assertThat(llm.calls).isEmpty();
        at(MON02.plusSeconds(10));
        automation.recover();
        assertThat(count("letters")).isEqualTo(1);
    }

    @Test
    void lateCronTriggerWithinGraceStillDelivers() {
        letter(1000);
        user(DayOfWeek.MONDAY);
        at(MON08.plus(Duration.ofMinutes(5)));
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void catchUpStartsMissedDeliveryOnceWithinGrace() {
        letter(1000);
        letter(2000);
        user(DayOfWeek.MONDAY);
        at(MON08.minusSeconds(30));
        automation.catchUpDelivery();
        assertThat(count("scheduled_job_runs")).isZero();
        at(MON08.plusSeconds(30));
        automation.catchUpDelivery();
        automation.catchUpDelivery();
        automation.delivery();
        assertThat(count("scheduled_job_runs")).isEqualTo(1);
        assertThat(mail.keys).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT slot_at FROM scheduled_job_runs", Timestamp.class)
                        .toInstant())
                .isEqualTo(MON08);
    }

    @Test
    void catchUpLeavesExistingRunToRecovery() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        mail.result = ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "TEMPORARY");
        at(MON08);
        automation.delivery();
        mail.result = null;
        at(MON08.plusSeconds(40));
        automation.catchUpDelivery();
        assertThat(count("scheduled_job_runs")).isEqualTo(1);
        assertThat(mail.keys).hasSize(1);
        assertThat(count("letter_deliveries")).isEqualTo(1);
    }

    @Test
    void catchUpStartsMissedGeneration() {
        topic(1000, true);
        at(MON02.plusSeconds(90));
        automation.catchUpGeneration();
        assertThat(count("letters")).isEqualTo(1);
        assertThat(count("scheduled_job_runs")).isEqualTo(1);
    }

    @Test
    void sourceLessGapStopsAutomaticGenerationInsteadOfSpendingOnLaterTopics() {
        UUID gap = topic(1000, false);
        topic(2000, true);
        automation.generation();
        assertThat(count("letters")).isZero();
        assertThat(count("topic_generation_jobs")).isZero();
        assertThat(llm.calls).isEmpty();
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_job_runs", String.class))
                .isEqualTo("MISSING_SOURCES");
        assertThat(topics.findById(gap).orElseThrow().getStatus()).isEqualTo(TopicStatus.PENDING);
    }

    @Test
    void earlierTopicBackoffPrevents0200FromStartingALaterTopic() {
        UUID first = topic(1000, true), later = topic(2000, true);
        at(MON02.minusSeconds(30));
        generationFailure();
        generation.generate(first);
        at(MON02);
        automation.generation();
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_job_runs", String.class))
                .isEqualTo("NOT_READY");
        assertThat(llm.calls).hasSize(1);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM topic_generation_jobs WHERE topic_id=?", Integer.class, later))
                .isZero();
        at(MON02.plusSeconds(30));
        llm.reset();
        automation.recover();
        assertThat(genState(first)).isEqualTo("SUCCEEDED");
        assertThat(count("letters")).isEqualTo(1);
        assertThat(llm.calls).hasSize(2);
    }

    @Test
    void recoveryDoesNotSpendOnLaterWaitingJobWhileEarlierGapIsNotDue() {
        UUID first = topic(1000, true), later = topic(2000, true);
        generationFailure();
        generation.generate(first);
        generation.generate(later);
        jdbc.update(
                "UPDATE topic_generation_jobs SET retry_at=? WHERE topic_id=?",
                Timestamp.from(MON02.plusSeconds(120)),
                first);
        at(MON02.plusSeconds(60));
        llm.reset();
        automation.recover();
        assertThat(llm.calls).isEmpty();
        assertThat(genState(later)).isEqualTo("WAITING");
        at(MON02.plusSeconds(120));
        automation.recover();
        assertThat(genState(first)).isEqualTo("SUCCEEDED");
        assertThat(genState(later)).isEqualTo("WAITING");
        automation.recover();
        assertThat(genState(later)).isEqualTo("SUCCEEDED");
    }

    @Test
    void recoveryOfBoundLaterRunWaitsForEarlierGapInsteadOfBypassingPriority() {
        UUID later = topic(2000, true);
        jobs.begin("GENERATION").orElseThrow();
        UUID first = topic(1000, true);
        at(MON02.plusSeconds(901));
        automation.recover();
        assertThat(llm.calls).isEmpty();
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_job_runs", String.class))
                .isEqualTo("WAITING_FOR_EARLIER_TOPIC");
        generation.generate(first);
        at(clock.instant().plusSeconds(30));
        automation.recover();
        assertThat(genState(later)).isEqualTo("SUCCEEDED");
    }

    @Test
    void missingSourcesAndNoTopicsHaveDistinctResults() {
        topic(1000, false);
        automation.generation();
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_job_runs", String.class))
                .isEqualTo("MISSING_SOURCES");
        assertThat(llm.calls).isEmpty();
        jdbc.update("DELETE FROM scheduled_job_runs");
        jdbc.update("DELETE FROM topics");
        automation.generation();
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_job_runs", String.class))
                .isEqualTo("NO_TOPICS");
    }

    @Test
    void waitingGenerationUsesBackoffAndRecoveryDoesNotCreateFreshTopics() {
        UUID t = topic(1000, true);
        topic(2000, true);
        generationFailure();
        automation.generation();
        assertThat(genState(t)).isEqualTo("WAITING");
        at(MON02.plusSeconds(59));
        automation.recover();
        assertThat(llm.calls).hasSize(1);
        at(MON02.plusSeconds(60));
        llm.reset();
        automation.recover();
        assertThat(genState(t)).isEqualTo("SUCCEEDED");
        assertThat(count("letters")).isEqualTo(1);
    }

    @Test
    void fourFailuresDeferFor24HoursThenNewCycle() {
        UUID t = topic(1000, true);
        generationFailure();
        automation.generation();
        for (int i = 0; i < 3; i++) {
            at(jdbc.queryForObject("SELECT retry_at FROM topic_generation_jobs WHERE topic_id=?", Timestamp.class, t)
                    .toInstant());
            automation.recover();
        }
        assertThat(genState(t)).isEqualTo("DEFERRED");
        assertThat(count("generation_attempts")).isEqualTo(4);
        Instant due = jdbc.queryForObject(
                        "SELECT retry_at FROM topic_generation_jobs WHERE topic_id=?", Timestamp.class, t)
                .toInstant();
        at(due.minusSeconds(1));
        automation.recover();
        assertThat(count("generation_attempts")).isEqualTo(4);
        at(due);
        llm.reset();
        automation.recover();
        assertThat(genState(t)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT cycle FROM topic_generation_jobs", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void expiredGenerationLeaseIsAbandonedAndUnknownCallThenRetriesAtBackoff() {
        UUID t = topic(1000, true);
        var claim = genStore.claim(t).orElseThrow();
        jdbc.update(
                "INSERT INTO generation_calls(attempt_id,role,provider,requested_model,prompt_version,status,created_at) VALUES(?,'WRITER','fake','fake','writer-v1','STARTED',?)",
                claim.attemptId(),
                Timestamp.from(MON02));
        at(MON02.plusSeconds(600));
        automation.recover();
        assertThat(jdbc.queryForObject("SELECT status FROM generation_attempts", String.class))
                .isEqualTo("ABANDONED");
        assertThat(jdbc.queryForObject("SELECT status FROM generation_calls", String.class))
                .isEqualTo("UNKNOWN");
        at(clock.instant().plusSeconds(60));
        automation.recover();
        assertThat(genState(t)).isEqualTo("SUCCEEDED");
    }

    @Test
    void boundGenerationRunRecoversAfterPublicationWithoutSelectingAnotherTopic() {
        UUID a = topic(1000, true);
        topic(2000, true);
        jobs.begin("GENERATION").orElseThrow();
        generation.generate(a);
        at(MON02.plusSeconds(901));
        automation.recover();
        assertThat(count("letters")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM scheduled_job_runs", String.class))
                .isEqualTo("COMPLETED");
    }

    @Test
    void boundTopicPublishedElsewhereCompletesRunWithoutRepeatedRetry() {
        UUID t = topic(1000, true);
        jobs.begin("GENERATION");
        curriculum.publish(t, "이미 공개", "Markdown 내용");
        at(MON02.plusSeconds(901));
        automation.recover();
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_job_runs", String.class))
                .isEqualTo("GENERATION_ALREADY_PUBLISHED");
        assertThat(count("letters")).isEqualTo(1);
        assertThat(llm.calls).isEmpty();
    }

    @Test
    void archivedBoundTopicCompletesWithoutCallingLlm() {
        UUID t = topic(1000, true);
        jobs.begin("GENERATION");
        curriculum.archiveTopic(t);
        at(MON02.plusSeconds(901));
        automation.recover();
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_job_runs", String.class))
                .isEqualTo("GENERATION_TOPIC_ARCHIVED");
        assertThat(count("letters")).isZero();
        assertThat(llm.calls).isEmpty();
    }

    @Test
    void activeLetterNeverRegenerated() {
        UUID t = topic(1000, true);
        generation.generate(t);
        automation.generation();
        assertThat(count("letters")).isEqualTo(1);
        assertThat(llm.calls).hasSize(2);
    }

    @ParameterizedTest
    @EnumSource(
            value = DayOfWeek.class,
            names = {"MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY"})
    void selectedWeekdayOnlyGetsOneLetter(DayOfWeek day) {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY);
        at(MON08.plus(Duration.ofDays(day.getValue() - 1)));
        automation.delivery();
        assertThat(count("letter_deliveries")).isEqualTo(day == DayOfWeek.TUESDAY || day == DayOfWeek.THURSDAY ? 0 : 1);
    }

    @Test
    void tuesdayThursdaySubscriberAndDistinctProgress() {
        UUID a = letter(1000), b = letter(2000);
        UUID first = user(DayOfWeek.MONDAY, DayOfWeek.TUESDAY), second = user(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY);
        at(MON08);
        automation.delivery();
        at(MON08.plus(Duration.ofDays(1)));
        automation.delivery();
        assertThat(jdbc.queryForObject(
                        "SELECT letter_id FROM letter_deliveries WHERE user_id=? AND scheduled_at=?",
                        UUID.class,
                        first,
                        Timestamp.from(clock.instant())))
                .isEqualTo(b);
        assertThat(jdbc.queryForObject("SELECT letter_id FROM letter_deliveries WHERE user_id=?", UUID.class, second))
                .isEqualTo(a);
    }

    @Test
    void duplicateDeliverySlotCannotSendTwoNewLetters() {
        letter(1000);
        letter(2000);
        user(DayOfWeek.MONDAY);
        at(MON08);
        automation.delivery();
        automation.delivery();
        automation.recover();
        assertThat(mail.keys).hasSize(1);
        assertThat(count("letter_deliveries")).isEqualTo(1);
    }

    @Test
    void pausedUnverifiedAndSuppressedUsersAreExcluded() {
        letter(1000);
        UUID paused = user(DayOfWeek.MONDAY), blocked = user(DayOfWeek.MONDAY), unverified = user(DayOfWeek.MONDAY);
        subscription.pause(paused);
        jdbc.update(
                "INSERT INTO email_suppressions(user_id,reason,created_at) VALUES(?,'COMPLAINED',?)",
                blocked,
                Timestamp.from(MON02));
        jdbc.update("UPDATE users SET email_verified_at=NULL WHERE id=?", unverified);
        at(MON08);
        automation.delivery();
        assertThat(count("scheduled_delivery_targets")).isZero();
        assertThat(mail.keys).isEmpty();
    }

    @Test
    void recipientFingerprintAloneExcludesNewSnapshotTarget() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        String email = users.findById(u).orElseThrow().getEmail();
        jdbc.update(
                "INSERT INTO recipient_suppressions(recipient_hash,reason,expires_at) VALUES(?,'BOUNCED',?)",
                RecipientPolicy.hash(email),
                Timestamp.from(MON08.plus(Duration.ofDays(90))));
        at(MON08);
        automation.delivery();
        assertThat(count("scheduled_delivery_targets")).isZero();
        assertThat(count("letter_deliveries")).isZero();
        assertThat(mail.keys).isEmpty();
    }

    @Test
    void blockedRecipientsCannotStarveRecoveryBatchForHealthyRecipient() {
        letter(1000);
        for (int i = 0; i < 25; i++) {
            UUID u = user(DayOfWeek.MONDAY);
            at(MON08);
            deliveries.prepareDueDelivery(u, MON08).orElseThrow();
            jdbc.update(
                    "UPDATE letter_deliveries SET created_at=? WHERE user_id=?",
                    Timestamp.from(MON08.minusSeconds(60)),
                    u);
            String email = users.findById(u).orElseThrow().getEmail();
            jdbc.update(
                    "INSERT INTO recipient_suppressions(recipient_hash,reason,expires_at) VALUES(?,'BOUNCED',?)",
                    RecipientPolicy.hash(email),
                    Timestamp.from(MON08.plus(Duration.ofDays(90))));
        }
        UUID healthy = user(DayOfWeek.MONDAY);
        at(MON08);
        UUID id = deliveries.prepareDueDelivery(healthy, MON08).orElseThrow().deliveryId();
        jdbc.update("UPDATE letter_deliveries SET created_at=? WHERE id=?", Timestamp.from(MON08), id);
        automation.recover();
        assertThat(dispatchStore.info(id).status()).isEqualTo("SENT");
        assertThat(mail.keys).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_deliveries WHERE status='PENDING'", Integer.class))
                .isEqualTo(25);
    }

    @Test
    void persistedWebhookEventsRecoverAfterCrashWithoutProviderRequests() {
        letter(1000);
        UUID learning = user(DayOfWeek.MONDAY), auth = user(DayOfWeek.MONDAY);
        // 인증 전용 사용자는 이번 학습 발송 대상에서 제외합니다.
        subscription.pause(auth);
        mail.providerName = "resend";
        at(MON08);
        automation.delivery();
        var info = dispatchStore.info(deliveryId(learning));
        UUID authRequest = UUID.randomUUID();
        String authMessage = "auth-recovery-msg";
        jdbc.update(
                "INSERT INTO auth_mail_requests(id,recipient_hash,created_at,provider_message_id,finished_at) VALUES(?,?,?,?,?)",
                authRequest,
                RecipientPolicy.hash(users.findById(auth).orElseThrow().getEmail()),
                Timestamp.from(MON08),
                authMessage,
                Timestamp.from(MON08));
        // Webhook의 수신 기록만 커밋하고 적용 전에 종료된 상태를 만듭니다.
        for (String message : List.of(info.messageId(), authMessage))
            jdbc.update(
                    """
                INSERT INTO email_provider_events(provider,event_id,message_id,event_type,event_at,hard_bounce)
                VALUES('resend',?,?,'email.complained',?,false)
                """,
                    UUID.randomUUID().toString(),
                    message,
                    Timestamp.from(MON08));
        automation.recover();
        automation.recover();
        assertThat(subscription.get(learning).status()).isEqualTo(SubscriptionStatus.PAUSED);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM recipient_suppressions", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM email_provider_events WHERE processed_at IS NOT NULL", Integer.class))
                .isEqualTo(2);
        assertThat(mail.keys).hasSize(1);
        assertThat(dispatchStore.info(info.deliveryId()).outcome()).isEqualTo("COMPLAINED");
    }

    @Test
    void persistedCorrelatedWebhookResolvesUnknownAcceptanceWithoutResend() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        mail.providerName = "resend";
        mail.result = ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "TIMEOUT");
        at(MON08);
        automation.delivery();
        UUID id = deliveryId(u);
        assertThat(dispatchStore.info(id).messageId()).isNull();
        jdbc.update(
                """
                INSERT INTO email_provider_events(provider,event_id,message_id,event_type,event_at,hard_bounce,correlation_id)
                VALUES('resend','correlated-recovery','recovered-message','email.delivered',?,false,?)
                """,
                Timestamp.from(MON08),
                id);
        at(MON08.plusSeconds(1));
        automation.recover();
        assertThat(dispatchStore.info(id).status()).isEqualTo("SENT");
        assertThat(dispatchStore.info(id).messageId()).isEqualTo("recovered-message");
        assertThat(dispatchStore.info(id).outcome()).isEqualTo("DELIVERED");
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void subscriptionAtOrAfterSlotIsNotBackfilled() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        jdbc.update("UPDATE subscriptions SET schedule_changed_at=? WHERE user_id=?", Timestamp.from(MON08), u);
        at(MON08);
        automation.delivery();
        assertThat(count("letter_deliveries")).isZero();
    }

    @Test
    void latestPauseAndScheduleRecheckedAfterSnapshot() {
        letter(1000);
        UUID p = user(DayOfWeek.MONDAY), s = user(DayOfWeek.MONDAY);
        at(MON08);
        var run = jobs.begin("DELIVERY").orElseThrow();
        subscription.pause(p);
        at(MON08.plusSeconds(1));
        subscription.updateSchedule(s, List.of(DayOfWeek.TUESDAY));
        jobs.release(run, "TEST_RESTART");
        at(MON08.plusSeconds(31));
        automation.recover();
        assertThat(count("letter_deliveries")).isZero();
        assertThat(mail.keys).isEmpty();
    }

    @Test
    void newWeekdayAppliesOnNextFutureSlot() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        at(MON02.plusSeconds(1));
        subscription.updateSchedule(u, List.of(DayOfWeek.TUESDAY));
        at(MON08);
        automation.delivery();
        assertThat(mail.keys).isEmpty();
        at(MON08.plus(Duration.ofDays(1)));
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void insertionBehindProgressIsDeliveredNextAndHistoryRevisionRetained() {
        UUID a = letter(1000);
        letter(3000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY);
        at(MON08);
        automation.delivery();
        UUID old = deliveryId(u);
        UUID revision = jdbc.queryForObject("SELECT revision_id FROM letter_deliveries WHERE id=?", UUID.class, old);
        UUID x = letter(2000);
        curriculum.revise(a, "수정 제목", "수정 내용");
        at(MON08.plus(Duration.ofDays(2)));
        automation.delivery();
        assertThat(jdbc.queryForObject("SELECT letter_id FROM letter_deliveries WHERE id=?", UUID.class, deliveryId(u)))
                .isEqualTo(x);
        assertThat(jdbc.queryForObject("SELECT revision_id FROM letter_deliveries WHERE id=?", UUID.class, old))
                .isEqualTo(revision);
    }

    @Test
    void archivedAndGapPreventWrongDispatch() {
        UUID a = topic(1000, false);
        curriculum.archiveTopic(a);
        UUID b = letter(2000);
        user(DayOfWeek.MONDAY);
        at(MON08);
        automation.delivery();
        assertThat(jdbc.queryForObject("SELECT letter_id FROM letter_deliveries", UUID.class))
                .isEqualTo(b);
    }

    @Test
    void retryOutsideSelectedSlotUsesSameKeyAndNeverStartsSecondLetter() {
        letter(1000);
        letter(2000);
        UUID u = user(DayOfWeek.MONDAY);
        mail.result = ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "TEMPORARY");
        at(MON08);
        automation.delivery();
        UUID d = deliveryId(u);
        String key = mail.keys.getFirst();
        at(MON08.plusSeconds(59));
        automation.recover();
        assertThat(mail.keys).hasSize(1);
        mail.result = null;
        at(MON08.plusSeconds(60));
        automation.recover();
        automation.recover();
        assertThat(mail.keys).containsExactly(key, key);
        assertThat(dispatchStore.info(d).status()).isEqualTo("SENT");
        assertThat(count("letter_deliveries")).isEqualTo(1);
    }

    @Test
    void failedPriorDeliveryRestartsOnNextSlotWithNewKeyWithoutAdvancing() {
        letter(1000);
        letter(2000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.TUESDAY);
        mail.result = ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "TEMPORARY");
        at(MON08);
        automation.delivery();
        mail.result = null;
        at(MON08.plus(Duration.ofDays(1)));
        automation.delivery();
        automation.delivery();
        // 멱등 키가 만료됐으므로 새 키로 같은 레터를 한 번만 보냅니다.
        assertThat(mail.keys).hasSize(2).doesNotHaveDuplicates();
        assertThat(count("letter_deliveries")).isEqualTo(1);
        assertThat(dispatchStore.info(deliveryId(u)).status()).isEqualTo("SENT");
    }

    @Test
    void unknownRequestCanRetryIdempotentlyWithinDeadline() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        mail.result = ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "TIMEOUT");
        at(MON08);
        automation.delivery();
        assertThat(dispatchStore.info(deliveryId(u)).failureKind()).isEqualTo("UNKNOWN");
        mail.result = null;
        at(MON08.plusSeconds(60));
        automation.recover();
        assertThat(new HashSet<>(mail.keys)).hasSize(1);
        assertThat(dispatchStore.info(deliveryId(u)).status()).isEqualTo("SENT");
    }

    private UUID exhaust(UUID user) {
        mail.result = ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "PROVIDER_UNAVAILABLE");
        at(MON08);
        automation.delivery();
        UUID d = deliveryId(user);
        for (int i = 0; i < 4; i++) {
            at(jdbc.queryForObject("SELECT retry_at FROM delivery_dispatches WHERE delivery_id=?", Timestamp.class, d)
                    .toInstant());
            automation.recover();
        }
        assertThat(mail.keys).hasSize(5);
        assertThat(dispatchStore.info(d).failureKind()).isEqualTo("EXHAUSTED");
        return d;
    }

    @Test
    void exhaustedAndReviewRestartOnlyOnNextDeliveryDay() {
        letter(1000);
        letter(2000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY);
        UUID d = exhaust(u);
        mail.result = null;
        // 당일과 선택하지 않은 요일에는 다시 시작하지 않습니다.
        automation.recover();
        at(MON08.plus(Duration.ofDays(1)));
        automation.delivery();
        automation.recover();
        jdbc.update("UPDATE delivery_dispatches SET failure_kind='REVIEW' WHERE delivery_id=?", d);
        automation.recover();
        assertThat(mail.keys).hasSize(5);
        at(MON08.plus(Duration.ofDays(2)));
        automation.delivery();
        assertThat(mail.keys).hasSize(6);
        assertThat(mail.keys.getLast()).isNotEqualTo(mail.keys.getFirst());
        assertThat(dispatchStore.info(d).status()).isEqualTo("SENT");
        // 다음 발송일부터는 그다음 레터로 넘어갑니다.
        at(MON08.plus(Duration.ofDays(7)));
        automation.delivery();
        assertThat(count("letter_deliveries")).isEqualTo(2);
        assertThat(mail.keys).hasSize(7);
    }

    @Test
    void restartedDeliveryGetsFreshRetriesAndCanRestartAgain() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY);
        UUID d = exhaust(u);
        at(MON08.plus(Duration.ofDays(1)));
        automation.delivery();
        for (int i = 0; i < 4; i++) {
            at(jdbc.queryForObject("SELECT retry_at FROM delivery_dispatches WHERE delivery_id=?", Timestamp.class, d)
                    .toInstant());
            automation.recover();
        }
        assertThat(mail.keys).hasSize(10);
        assertThat(new HashSet<>(mail.keys)).hasSize(2);
        mail.result = null;
        at(MON08.plus(Duration.ofDays(2)));
        automation.delivery();
        assertThat(new HashSet<>(mail.keys)).hasSize(3);
        assertThat(dispatchStore.info(d).status()).isEqualTo("SENT");
    }

    @Test
    void restartWithinIdempotencyWindowKeepsKey() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.TUESDAY);
        UUID d = exhaust(u);
        mail.result = null;
        Instant tuesday = MON08.plus(Duration.ofDays(1));
        jdbc.update(
                "UPDATE delivery_dispatches SET first_attempt_at=? WHERE delivery_id=?",
                Timestamp.from(tuesday.minus(Duration.ofHours(22))),
                d);
        at(tuesday);
        automation.delivery();
        assertThat(mail.keys).hasSize(6);
        assertThat(new HashSet<>(mail.keys)).hasSize(1);
        assertThat(dispatchStore.info(d).status()).isEqualTo("SENT");
    }

    @Test
    void permanentlyRejectedDeliveryStaysHeldOnNextSlot() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.TUESDAY);
        mail.result = ProviderResult.failure(ProviderResult.Kind.PERMANENT, "PROVIDER_REJECTED");
        at(MON08);
        automation.delivery();
        mail.result = null;
        at(MON08.plus(Duration.ofDays(1)));
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
        assertThat(dispatchStore.info(deliveryId(u)).failureKind()).isEqualTo("PERMANENT");
    }

    @Test
    void twentyThreeHourDeadlineOverridesRetryTimeAndMarksReview() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        mail.result = ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "TIMEOUT");
        at(MON08);
        automation.delivery();
        UUID d = deliveryId(u);
        jdbc.update(
                "UPDATE delivery_dispatches SET retry_at=? WHERE delivery_id=?",
                Timestamp.from(MON08.plus(Duration.ofDays(3))),
                d);
        at(MON08.plus(Duration.ofHours(23)));
        automation.recover();
        assertThat(dispatchStore.info(d).failureKind()).isEqualTo("REVIEW");
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void staleDispatchLeaseRecoversSameFixedRequest() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        at(MON08);
        UUID d = deliveries.prepareDueDelivery(u, MON08).orElseThrow().deliveryId();
        var original = dispatchStore.claim(d, true).orElseThrow();
        at(MON08.plusSeconds(300));
        automation.recover();
        assertThat(dispatchStore.info(d).status()).isEqualTo("SENT");
        assertThat(mail.keys).containsExactly(original.key());
    }

    @Test
    void preparedButUnstartedDeliveryRechecksScheduleDuringRecovery() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        at(MON08);
        deliveries.prepareDueDelivery(u, MON08).orElseThrow();
        at(MON08.plusSeconds(1));
        subscription.updateSchedule(u, List.of(DayOfWeek.TUESDAY));
        automation.recover();
        assertThat(mail.keys).isEmpty();
        assertThat(count("letter_deliveries")).isEqualTo(1);
        at(MON08.plus(Duration.ofDays(1)));
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void partialRunCrashAfterSendBeforeCheckpointResumesWithoutDuplicate() {
        letter(1000);
        letter(2000);
        UUID u = user(DayOfWeek.MONDAY);
        UUID other = user(DayOfWeek.MONDAY);
        at(MON08);
        jobs.begin("DELIVERY").orElseThrow();
        dispatch.sendDue(u, MON08);
        at(MON08.plusSeconds(901));
        automation.recover();
        assertThat(count("letter_deliveries")).isEqualTo(2);
        assertThat(mail.keys).hasSize(2);
        assertThat(count("scheduled_delivery_targets")).isEqualTo(2);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM scheduled_delivery_targets WHERE status='DONE'", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void priorDateUnstartedTargetsExpireWithoutCatchup() {
        letter(1000);
        user(DayOfWeek.MONDAY);
        at(MON08);
        jobs.begin("DELIVERY");
        at(MON08.plus(Duration.ofDays(1)));
        automation.recover();
        assertThat(mail.keys).isEmpty();
        assertThat(jdbc.queryForObject("SELECT result_code FROM scheduled_delivery_targets", String.class))
                .isEqualTo("SLOT_EXPIRED");
    }

    @Test
    void snapshotDoesNotAddNewSubscriberOnRecovery() {
        letter(1000);
        UUID first = user(DayOfWeek.MONDAY);
        at(MON08);
        jobs.begin("DELIVERY");
        UUID late = user(DayOfWeek.MONDAY);
        jdbc.update(
                "UPDATE subscriptions SET schedule_changed_at=? WHERE user_id=?",
                Timestamp.from(MON08.plusSeconds(1)),
                late);
        at(MON08.plusSeconds(901));
        automation.recover();
        assertThat(count("scheduled_delivery_targets")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT user_id FROM letter_deliveries", UUID.class))
                .isEqualTo(first);
    }

    @Test
    void concurrentSlotAndRecoveryAreSafe() throws Exception {
        letter(1000);
        letter(2000);
        user(DayOfWeek.MONDAY);
        at(MON08);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var gate = new CountDownLatch(1);
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 3; i++)
                tasks.add(pool.submit(() -> {
                    try {
                        gate.await();
                        automation.delivery();
                        automation.recover();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
            gate.countDown();
            for (var f : tasks) f.get(15, TimeUnit.SECONDS);
        }
        assertThat(count("scheduled_job_runs")).isEqualTo(1);
        assertThat(count("letter_deliveries")).isEqualTo(1);
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void perRecipientProviderFailureDoesNotStopOtherRecipients() {
        letter(1000);
        user(DayOfWeek.MONDAY);
        user(DayOfWeek.MONDAY);
        mail.handler = (payload, key) -> mail.keys.size() == 1
                ? ProviderResult.failure(ProviderResult.Kind.PERMANENT, "INVALID_ADDRESS")
                : ProviderResult.accepted(key);
        at(MON08);
        automation.delivery();
        assertThat(count("letter_deliveries")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_deliveries WHERE status='SENT'", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void databaseFailureRetainsPendingRecipientAndAllowsOthers() {
        letter(1000);
        UUID bad = user(DayOfWeek.MONDAY), good = user(DayOfWeek.MONDAY);
        jdbc.execute(
                "CREATE FUNCTION fail_one_scheduler_test() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.user_id='"
                        + bad + "'::uuid THEN RAISE EXCEPTION 'test failure'; END IF; RETURN NEW; END $$");
        jdbc.execute(
                "CREATE TRIGGER fail_scheduler BEFORE INSERT ON letter_deliveries FOR EACH ROW EXECUTE FUNCTION fail_one_scheduler_test()");
        try {
            at(MON08);
            automation.delivery();
            assertThat(count("letter_deliveries")).isEqualTo(1);
            assertThat(jdbc.queryForObject(
                            "SELECT status FROM scheduled_delivery_targets WHERE user_id=?", String.class, bad))
                    .isEqualTo("PENDING");
        } finally {
            jdbc.execute("DROP TRIGGER fail_scheduler ON letter_deliveries");
            jdbc.execute("DROP FUNCTION fail_one_scheduler_test()");
        }
        at(MON08.plusSeconds(60));
        automation.recover();
        assertThat(count("letter_deliveries")).isEqualTo(2);
        assertThat(mail.keys).hasSize(2);
    }

    @Test
    void rateLimitWaitsWithoutBurningOtherRecipientAttempts() {
        letter(1000);
        user(DayOfWeek.MONDAY);
        user(DayOfWeek.MONDAY);
        mail.result =
                new ProviderResult(ProviderResult.Kind.RETRYABLE, "RATE_LIMITED", null, Duration.ofMinutes(10), "NONE");
        at(MON08);
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
        at(MON08.plusSeconds(599));
        automation.recover();
        assertThat(mail.keys).hasSize(1);
        mail.result = null;
        at(MON08.plusSeconds(600));
        automation.recover();
        assertThat(mail.keys).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_deliveries WHERE status='SENT'", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void defaultsDisableCallbacksAndMetricsObserveDatabase() {
        topic(1000, true);
        letter(2000);
        user(DayOfWeek.MONDAY);
        at(MON02);
        scheduler.generate();
        at(MON08);
        scheduler.deliver();
        scheduler.recover();
        assertThat(count("scheduled_job_runs")).isZero();
        automation.delivery();
        assertThat(meters.get("csletter.automation.delivery.last.run").gauge().value())
                .isEqualTo(MON08.getEpochSecond());
        assertThat(meters.get("csletter.automation.delivery.accepted").gauge().value())
                .isZero();
    }

    @Test
    void expiredRunOwnerCannotCheckpointOrPublishAnotherRecipient() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY);
        at(MON08);
        var old = jobs.begin("DELIVERY").orElseThrow();
        at(MON08.plusSeconds(900));
        assertThat(jobs.refresh(old)).isFalse();
        var fresh = jobs.claim(old.id()).orElseThrow();
        jobs.targetResult(old, u, null, "ACCEPTED");
        assertThat(jdbc.queryForObject("SELECT status FROM scheduled_delivery_targets", String.class))
                .isEqualTo("PENDING");
        assertThat(jobs.refresh(fresh)).isTrue();
    }

    @Test
    void cronZoneExplicitAndJvmUtcClockMapsKstCorrectly() throws Exception {
        var gen = AutomationScheduler.class
                .getMethod("generate")
                .getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);
        var send = AutomationScheduler.class
                .getMethod("deliver")
                .getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);
        assertThat(gen.zone()).isEqualTo("Asia/Seoul");
        assertThat(gen.cron()).isEqualTo("0 0 2 * * MON-SAT");
        assertThat(send.zone()).isEqualTo("Asia/Seoul");
        assertThat(send.cron()).isEqualTo("0 0 8 * * MON-FRI");
        assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
    }

    @ParameterizedTest
    @ValueSource(strings = {"email.bounced", "email.complained"})
    void negativeWebhookPreventsFutureSlotEvenAfterResume(String event) {
        letter(1000);
        letter(2000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY);
        mail.providerName = "resend";
        at(MON08);
        automation.delivery();
        var info = dispatchStore.info(deliveryId(u));
        dispatchStore.event("event_" + event, info.messageId(), event, clock.instant(), true, null);
        assertThat(subscription.get(u).status()).isEqualTo(SubscriptionStatus.PAUSED);
        at(MON08.plusSeconds(1));
        assertThatThrownBy(() -> subscription.resumeSubscription(u)).hasMessage("RECIPIENT_BLOCKED");
        // 재개 거절을 우회해 ACTIVE가 되더라도 발송 단계가 한 번 더 막습니다.
        jdbc.update("UPDATE subscriptions SET status='ACTIVE' WHERE user_id=?", u);
        at(MON08.plus(Duration.ofDays(2)));
        automation.delivery();
        automation.recover();
        assertThat(count("letter_deliveries")).isEqualTo(1);
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void pauseAfterProviderClaimKeepsAcceptedResultAndStopsFutureLetters() {
        letter(1000);
        letter(2000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY);
        mail.handler = (payload, key) -> {
            subscription.pause(u);
            return ProviderResult.accepted(key);
        };
        at(MON08);
        automation.delivery();
        assertThat(dispatchStore.info(deliveryId(u)).status()).isEqualTo("SENT");
        assertThat(subscription.get(u).status()).isEqualTo(SubscriptionStatus.PAUSED);
        at(MON08.plus(Duration.ofDays(2)));
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void unstartedPreparedDeliveryFromPriorDateWaitsForNextSelectedSlot() {
        letter(1000);
        UUID u = user(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY);
        at(MON08);
        deliveries.prepareDueDelivery(u, MON08);
        at(MON08.plus(Duration.ofDays(1)));
        automation.recover();
        assertThat(mail.keys).isEmpty();
        at(MON08.plus(Duration.ofDays(2)));
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
        assertThat(count("letter_deliveries")).isEqualTo(1);
    }

    @Test
    void oneRunKeepsSendingBeyondBatchSize() {
        letter(1000);
        for (int i = 0; i < 30; i++) user(DayOfWeek.MONDAY);
        at(MON08);
        automation.delivery();
        assertThat(mail.keys).hasSize(30);
        assertThat(count("letter_deliveries")).isEqualTo(30);
        assertThat(count("scheduled_job_runs")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM scheduled_job_runs", String.class))
                .isEqualTo("COMPLETED");
    }

    @Test
    void metricsAreNotAccessibleToOrdinaryMembers() throws Exception {
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/actuator/metrics"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                        .isUnauthorized());
        UUID u = user(DayOfWeek.MONDAY);
        mvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/actuator/metrics/csletter.automation.delivery.accepted")
                                .with(org.springframework.security.test.web.servlet.request
                                        .SecurityMockMvcRequestPostProcessors.user(
                                        new dev.csletter.auth.UserPrincipal(u, "metrics@example.com"))))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                        .isForbidden());
    }

    @Test
    void v4UpgradePreservesUsersSubscriptionsRevisionsAndSentHistory() {
        String schema = "m6_upgrade";
        var old = org.flywaydb.core.Flyway.configure()
                .dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())
                .schemas(schema)
                .defaultSchema(schema)
                .target("4")
                .load();
        old.migrate();
        String url = pg.getJdbcUrl() + (pg.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + schema;
        var db = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                url, pg.getUsername(), pg.getPassword()));
        UUID u = UUID.randomUUID(),
                t = UUID.randomUUID(),
                l = UUID.randomUUID(),
                r = UUID.randomUUID(),
                d = UUID.randomUUID();
        db.update(
                "INSERT INTO users(id,email,created_at,email_verified_at) VALUES(?,'upgrade@example.com',?,?)",
                u,
                Timestamp.from(MON02),
                Timestamp.from(MON02));
        db.update(
                "INSERT INTO subscriptions(id,user_id,status,schedule_changed_at,created_at) VALUES(?,?,'PAUSED',?,?)",
                UUID.randomUUID(),
                u,
                Timestamp.from(MON02),
                Timestamp.from(MON02));
        db.update(
                "INSERT INTO topics(id,category,question,sort_order,status,created_at) VALUES(?,'Java','Upgrade question',1000,'GENERATED',?)",
                t,
                Timestamp.from(MON02));
        db.update(
                "INSERT INTO letters(id,topic_id,sort_order,status,created_at) VALUES(?,?,1000,'ACTIVE',?)",
                l,
                t,
                Timestamp.from(MON02));
        db.update(
                "INSERT INTO letter_revisions(id,letter_id,revision,title,content_markdown,created_at) VALUES(?,?,1,'Original title','Original markdown',?)",
                r,
                l,
                Timestamp.from(MON02));
        db.update(
                "INSERT INTO letter_deliveries(id,user_id,letter_id,revision_id,scheduled_at,status,attempt_count,sent_at,created_at) VALUES(?,?,?,?,?,'SENT',1,?,?)",
                d,
                u,
                l,
                r,
                Timestamp.from(MON08),
                Timestamp.from(MON08),
                Timestamp.from(MON08));
        db.update(
                "INSERT INTO email_suppressions(user_id,reason,created_at) VALUES(?,'BOUNCED',?)",
                u,
                Timestamp.from(MON02));
        var current = org.flywaydb.core.Flyway.configure()
                .dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())
                .schemas(schema)
                .defaultSchema(schema)
                .load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(6);
        current.validate();
        assertThat(db.queryForObject(
                        "SELECT revision_id FROM letter_deliveries WHERE id=? AND status='SENT'", UUID.class, d))
                .isEqualTo(r);
        assertThat(db.queryForObject("SELECT status FROM subscriptions WHERE user_id=?", String.class, u))
                .isEqualTo("PAUSED");
        assertThat(db.queryForObject("SELECT content_markdown FROM letter_revisions WHERE id=?", String.class, r))
                .isEqualTo("Original markdown");
        assertThat(db.queryForObject("SELECT count(*) FROM scheduled_job_runs", Integer.class))
                .isZero();
        assertThat(db.queryForObject("SELECT recipient_hash FROM recipient_suppressions", String.class))
                .isEqualTo(dev.csletter.email.RecipientPolicy.hash("upgrade@example.com"));
        assertThat(db.queryForObject("SELECT privacy_version FROM users WHERE id=?", String.class, u))
                .isNull();
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }

        @Bean
        @Primary
        FakeMail fakeMail() {
            return new FakeMail();
        }

        @Bean
        @Primary
        ScriptedLlm scriptedLlm(ObjectMapper json) {
            return new ScriptedLlm(json);
        }
    }

    static class MutableClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(MON02);

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId z) {
            return this;
        }

        public Instant instant() {
            return now.get();
        }
    }

    static class ScriptedLlm extends FakeLlmProvider {
        final List<Request> calls = new CopyOnWriteArrayList<>();
        volatile Function<Request, Response> handler;

        ScriptedLlm(ObjectMapper json) {
            super(json);
            reset();
        }

        void reset() {
            calls.clear();
            handler = super::complete;
        }

        public Response complete(Request r) {
            calls.add(r);
            return handler.apply(r);
        }
    }

    static class FakeMail implements LetterMailProvider {
        final List<String> keys = new CopyOnWriteArrayList<>();
        volatile ProviderResult result;
        volatile String providerName;
        volatile java.util.function.BiFunction<String, String, ProviderResult> handler;

        void reset() {
            keys.clear();
            result = null;
            providerName = "fake-mail";
            handler = (payload, key) -> result == null ? ProviderResult.accepted(key) : result;
        }

        public String name() {
            return providerName;
        }

        public boolean supportsIdempotency() {
            return true;
        }

        public ProviderResult send(String payload, String key) {
            keys.add(key);
            return handler.apply(payload, key);
        }
    }
}

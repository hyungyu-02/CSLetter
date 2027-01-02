package dev.csletter.generation;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.curriculum.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

/** 실제 DB의 예약/사용/반환 및 생성 흐름만 검증합니다. Provider는 네트워크가 없는 테스트 구현입니다. */
@SpringBootTest(
        properties = {
            "csletter.generation.calls-enabled=true",
            "csletter.generation.daily-call-limit=6",
            "csletter.generation.research.mode=web"
        })
@ActiveProfiles("test")
@Testcontainers
@Import(GenerationBudgetIntegrationTest.Config.class)
class GenerationBudgetIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
    }

    static final Instant NOW = Instant.parse("2026-11-12T17:00:00Z");

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TopicRepository topics;

    @Autowired
    GenerationStore store;

    @Autowired
    LetterGenerationService generation;

    @Autowired
    LlmCallBudget budget;

    @Autowired
    TestClock clock;

    @Autowired
    TestProvider provider;

    @MockitoBean(name = "sourceRetriever")
    SourceRetriever source;

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_suppressions, email_provider_events, delivery_dispatches, email_provider_limits, development_mail_users, auth_tokens, auth_rate_limits, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users");
        clock.now.set(NOW);
        provider.failRole = null;
        provider.calls.clear();
    }

    UUID topic(long order) {
        var t = topics.saveAndFlush(new Topic("자료구조", "Deque 질문 " + order, order));
        store.addSource(t.getId(), DevelopmentGenerationFixture.SOURCE, null);
        return t.getId();
    }

    long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class);
    }

    long used() {
        return jdbc.queryForObject("SELECT COALESCE(sum(call_count),0) FROM llm_daily_usage", Long.class);
    }

    long held() {
        return jdbc.queryForObject("SELECT COALESCE(sum(reserved_calls),0) FROM llm_daily_usage", Long.class);
    }

    Map<String, Object> job(UUID topic) {
        return jdbc.queryForMap("SELECT * FROM topic_generation_jobs WHERE topic_id=?", topic);
    }

    @Test
    void successfulWebGenerationUsesThreeCallsAndLeavesNoReservation() {
        UUID t = topic(1000);
        generation.generate(t);
        assertThat(job(t).get("status")).isEqualTo("SUCCEEDED");
        assertThat(used()).isEqualTo(3);
        assertThat(held()).isZero();
        assertThat(provider.calls)
                .extracting(LlmProvider.Request::role)
                .containsExactly("RESEARCHER", "WRITER", "REVIEWER");
        assertThat(provider.calls)
                .extracting(LlmProvider.Request::attemptId)
                .doesNotContainNull()
                .containsOnly(provider.calls.getFirst().attemptId());
        assertThat(count("generation_attempts")).isEqualTo(1);
        verifyNoInteractions(source);
    }

    @ParameterizedTest
    @ValueSource(strings = {"RESEARCHER", "WRITER", "REVIEWER"})
    void failedCallCountsAsUsedButUnusedReservationIsReturned(String role) {
        provider.failRole = role;
        UUID t = topic(1000);
        generation.generate(t);
        int expected = List.of("RESEARCHER", "WRITER", "REVIEWER").indexOf(role) + 1;
        assertThat(used()).isEqualTo(expected);
        assertThat(held()).isZero();
        assertThat(job(t).get("status")).isEqualTo("WAITING");
        assertThat(job(t).get("attempt_count")).isEqualTo(1);
        assertThat(job(t).get("failure_stage")).isEqualTo(role);
    }

    @Test
    void twoRemainingCallsCannotStartResearchOrBurnAnAttempt() {
        for (int i = 0; i < 4; i++) budget.reserve();
        UUID t = topic(1000);
        generation.generate(t);
        assertThat(provider.calls).isEmpty();
        assertThat(count("generation_attempts")).isZero();
        assertThat(job(t).get("attempt_count")).isEqualTo(0);
        assertThat(job(t).get("failure_stage")).isEqualTo("BUDGET");
        assertThat(job(t).get("failure_code")).isEqualTo("LLM_DAILY_LIMIT");
        assertThat(((Timestamp) job(t).get("retry_at")).toInstant()).isEqualTo(Instant.parse("2026-11-13T15:00:00Z"));
        assertThat(used()).isEqualTo(4);
        assertThat(held()).isZero();
        clock.now.set(((Timestamp) job(t).get("retry_at")).toInstant());
        generation.generate(t);
        assertThat(job(t).get("status")).isEqualTo("SUCCEEDED");
        assertThat(job(t).get("attempt_count")).isEqualTo(1);
    }

    @Test
    void concurrentTopicsCannotOverbookDailyCapacity() throws Exception {
        var ids = List.of(topic(1000), topic(2000), topic(3000));
        var gate = new CountDownLatch(1);
        var accepted = new ArrayList<GenerationData.Claim>();
        try (var pool = Executors.newFixedThreadPool(3)) {
            var tasks = new ArrayList<Future<Optional<GenerationData.Claim>>>();
            for (var id : ids)
                tasks.add(pool.submit(() -> {
                    gate.await();
                    return store.claim(id);
                }));
            gate.countDown();
            for (var task : tasks) task.get(10, TimeUnit.SECONDS).ifPresent(accepted::add);
        }
        assertThat(accepted).hasSize(2);
        assertThat(used()).isZero();
        assertThat(held()).isEqualTo(6);
        assertThat(count("generation_attempts")).isEqualTo(2);
        assertThatThrownBy(budget::reserve).hasMessage("LLM_DAILY_LIMIT");
        var a = accepted.getFirst();
        budget.consume(a.attemptId());
        budget.consume(a.attemptId());
        budget.consume(a.attemptId());
        assertThatThrownBy(() -> budget.consume(a.attemptId())).hasMessage("LLM_ATTEMPT_BUDGET_EXHAUSTED");
        assertThat(used()).isEqualTo(3);
        assertThat(held()).isEqualTo(3);
        budget.release(accepted.getLast().attemptId());
        assertThat(held()).isZero();
    }

    @Test
    void failureFreesUnusedCapacityForAnotherTopicWithoutRefundingUsedCall() {
        var a = store.claim(topic(1000)).orElseThrow();
        budget.consume(a.attemptId());
        store.fail(a, "RESEARCHER", new GenerationFailure("LLM_TIMEOUT", true));
        assertThat(used()).isEqualTo(1);
        assertThat(held()).isZero();
        var b = store.claim(topic(2000)).orElseThrow();
        assertThat(held()).isEqualTo(3);
        budget.release(b.attemptId());
        budget.release(b.attemptId());
        assertThat(held()).isZero();
        assertThat(used()).isEqualTo(1);
    }

    @Test
    void leaseExpiryReleasesUnusedReservationAndBlocksLateWorker() {
        UUID t = topic(1000);
        var a = store.claim(t).orElseThrow();
        budget.consume(a.attemptId());
        clock.now.set(NOW.plusSeconds(600));
        assertThat(store.claim(t)).isEmpty();
        assertThat(held()).isZero();
        assertThat(used()).isEqualTo(1);
        assertThatThrownBy(() -> budget.consume(a.attemptId())).hasMessage("LLM_ATTEMPT_BUDGET_EXHAUSTED");
        clock.now.set(NOW.plusSeconds(660));
        assertThat(store.claim(t)).isPresent();
        assertThat(held()).isEqualTo(3);
    }

    @Test
    void crossingKstMidnightMovesOnlyUnusedReservationAndChargesNewDay() {
        clock.now.set(Instant.parse("2026-11-13T14:59:59Z"));
        var a = store.claim(topic(1000)).orElseThrow();
        budget.consume(a.attemptId());
        clock.now.set(Instant.parse("2026-11-13T15:00:00Z"));
        budget.consume(a.attemptId());
        assertThat(jdbc.queryForMap(
                        "SELECT call_count,reserved_calls FROM llm_daily_usage WHERE usage_date='2026-11-13'"))
                .containsEntry("call_count", 1)
                .containsEntry("reserved_calls", 0);
        assertThat(jdbc.queryForMap(
                        "SELECT call_count,reserved_calls FROM llm_daily_usage WHERE usage_date='2026-11-14'"))
                .containsEntry("call_count", 1)
                .containsEntry("reserved_calls", 1);
        budget.release(a.attemptId());
        assertThat(used()).isEqualTo(2);
        assertThat(held()).isZero();
    }

    @Test
    void singleCallCannotConsumeAnotherAttemptsReservation() {
        var a = store.claim(topic(1000)).orElseThrow();
        var b = store.claim(topic(2000)).orElseThrow();
        for (int i = 0; i < 3; i++) budget.consume(a.attemptId());
        assertThatThrownBy(() -> budget.consume(a.attemptId())).hasMessage("LLM_ATTEMPT_BUDGET_EXHAUSTED");
        for (int i = 0; i < 3; i++) budget.consume(b.attemptId());
        assertThat(used()).isEqualTo(6);
        assertThat(held()).isZero();
    }

    @Test
    void admissionReclaimsReservationFromCrashedArchivedWork() {
        var a = store.claim(topic(1000)).orElseThrow();
        budget.consume(a.attemptId());
        jdbc.update("UPDATE topics SET status='ARCHIVED' WHERE id=?", a.topicId());
        var b = store.claim(topic(2000)).orElseThrow();
        assertThat(used()).isEqualTo(1);
        assertThat(held()).isEqualTo(3);
        assertThatThrownBy(() -> budget.consume(a.attemptId())).hasMessage("LLM_ATTEMPT_BUDGET_EXHAUSTED");
        budget.release(b.attemptId());
        assertThat(held()).isZero();
    }

    @Test
    void expiredWorkerCannotSpendQuotaEvenBeforeRecoveryHasRun() {
        var a = store.claim(topic(1000)).orElseThrow();
        clock.now.set(NOW.plusSeconds(600));
        assertThatThrownBy(() -> budget.consume(a.attemptId())).hasMessage("LEASE_LOST");
        assertThat(used()).isZero();
        var b = store.claim(topic(2000)).orElseThrow();
        assertThat(held()).isEqualTo(3);
        budget.release(b.attemptId());
        assertThat(held()).isZero();
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }

        @Bean
        @Primary
        TestProvider testProvider(ObjectMapper json, LlmCallBudget budget) {
            return new TestProvider(json, budget);
        }
    }

    static class TestClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(NOW);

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

    static class TestProvider implements LlmProvider {
        final FakeLlmProvider fake;
        final LlmCallBudget budget;
        final List<Request> calls = new CopyOnWriteArrayList<>();
        volatile String failRole;

        TestProvider(ObjectMapper json, LlmCallBudget budget) {
            this.fake = new FakeLlmProvider(json);
            this.budget = budget;
        }

        public String name() {
            return "openai";
        }

        public Response complete(Request request) {
            budget.consume(request.attemptId());
            calls.add(request);
            if (request.role().equals(failRole)) throw new GenerationFailure("LLM_TIMEOUT", true);
            if (request.role().equals("RESEARCHER"))
                return new Response(
                        "조사 근거와 한계를 설명하는 모의 자료. ".repeat(20),
                        request.model(),
                        null,
                        null,
                        null,
                        "completed",
                        new WebEvidence(
                                1,
                                List.of(new Citation(DevelopmentGenerationFixture.SOURCE, "Deque")),
                                List.of(DevelopmentGenerationFixture.SOURCE)));
            return fake.complete(request);
        }
    }
}

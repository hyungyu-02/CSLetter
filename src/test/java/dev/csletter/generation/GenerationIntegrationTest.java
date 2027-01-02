package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.*;
import dev.csletter.auth.UserPrincipal;
import dev.csletter.curriculum.*;
import dev.csletter.delivery.*;
import dev.csletter.subscription.*;
import dev.csletter.user.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Import(GenerationIntegrationTest.Config.class)
class GenerationIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:17").withDatabaseName("csletter_generation_test");

    @DynamicPropertySource
    static void db(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TopicRepository topics;

    @Autowired
    LetterRepository letters;

    @Autowired
    LetterRevisionRepository revisions;

    @Autowired
    CurriculumService curriculum;

    @Autowired
    LetterGenerationService generation;

    @Autowired
    GenerationStore store;

    @Autowired
    ScriptedLlm llm;

    @Autowired
    TestClock clock;

    @Autowired
    ObjectMapper json;

    @Autowired
    ProgressService progress;

    @Autowired
    DeliveryService delivery;

    @Autowired
    UserRepository users;

    @Autowired
    SubscriptionRepository subscriptions;

    @Autowired
    MockMvc mvc;

    @MockitoBean(name = "sourceRetriever")
    SourceRetriever source;

    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    WebResearch research;

    @MockitoBean
    dev.csletter.notify.LetterNotifier notifier;

    UUID a, b, user;
    static Instant NOW = Instant.parse("2026-10-11T23:00:00Z");

    @BeforeEach
    void resetDb() {
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_suppressions, email_provider_events, delivery_dispatches, email_provider_limits, development_mail_users, auth_tokens, auth_rate_limits, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users");
        clock.now.set(NOW);
        llm.reset();
        when(source.retrieve(any()))
                .thenAnswer(call -> new FixtureSourceRetriever(clock).retrieve(call.getArgument(0)));
        a = topic("Deque 질문 A", 1000, true);
        b = topic("Deque 질문 B", 2000, true);
        var account = users.saveAndFlush(new User("student@example.com"));
        user = account.getId();
        subscriptions.saveAndFlush(new Subscription(account, Set.of(DayOfWeek.MONDAY), NOW.minusSeconds(1)));
    }

    UUID topic(String question, long order, boolean ref) {
        var t = topics.saveAndFlush(new Topic("Java·JVM", question, order));
        if (ref) store.addSource(t.getId(), DevelopmentGenerationFixture.SOURCE, "deque-v1");
        return t.getId();
    }

    Map<String, Object> job(UUID id) {
        return jdbc.queryForMap("SELECT * FROM topic_generation_jobs WHERE topic_id=?", id);
    }

    String state(UUID id) {
        return (String) job(id).get("status");
    }

    void advance(Duration d) {
        clock.now.updateAndGet(v -> v.plus(d));
    }

    void retryDue(UUID id) {
        Timestamp retry = (Timestamp) job(id).get("retry_at");
        clock.now.set(retry.toInstant());
    }

    void regenerateToLimit(UUID id) {
        generation.generate(id);
        for (int i = 1; i < 4; i++) {
            retryDue(id);
            generation.generate(id);
        }
    }

    LlmProvider.Response changed(
            LlmProvider.Request request,
            java.util.function.Consumer<com.fasterxml.jackson.databind.node.ObjectNode> modify) {
        var response = llm.original(request);
        var tree = (com.fasterxml.jackson.databind.node.ObjectNode) GenerationJson.parse(response.text());
        modify.accept(tree);
        return new LlmProvider.Response(
                tree.toString(),
                request.model(),
                "response_test",
                "request_test",
                new LlmProvider.Usage(100L, 10L, 200L),
                "completed");
    }

    @Test
    void ungeneratedTopicPublishesMarkdownRevisionAndMetadata() {
        generation.generate(a);
        var letter = letters.findByTopicId(a).orElseThrow();
        assertThat(letter.getStatus()).isEqualTo(LetterStatus.ACTIVE);
        assertThat(letter.getSortOrder()).isEqualTo(1000);
        var revision =
                revisions.findFirstByLetterIdOrderByRevisionDesc(letter.getId()).orElseThrow();
        assertThat(revision.getRevision()).isEqualTo(1);
        assertThat(revision.getContentMarkdown()).contains("## 핵심 답변", "```java");
        assertThat(revision.getLetter().getId()).isEqualTo(letter.getId());
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM generation_calls WHERE prompt_version IN ('writer-v4','reviewer-v4') AND input_tokens=100",
                        Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT kind FROM generation_sources", String.class))
                .isEqualTo("FIXTURE");
        assertThat(jdbc.queryForObject("SELECT content_sha256 FROM generation_sources", String.class))
                .hasSize(64);
        assertThat(progress.nextLetter(user).orElseThrow().getId()).isEqualTo(letter.getId());
    }

    @Test
    void nextTopicFollowsSortAndSkipsCompleted() {
        generation.generateNext().orElseThrow();
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        generation.generateNext().orElseThrow();
        assertThat(state(b)).isEqualTo("SUCCEEDED");
        assertThat(generation.generateNext()).isEmpty();
    }

    @Test
    void duplicateCompletedRequestsNeverAddLetterOrRevision() {
        generation.generate(a);
        UUID id = letters.findByTopicId(a).orElseThrow().getId();
        generation.generate(a);
        generation.generate(a);
        assertThat(letters.count()).isEqualTo(1);
        assertThat(revisions.count()).isEqualTo(1);
        assertThat(letters.findByTopicId(a).orElseThrow().getId()).isEqualTo(id);
        assertThat(llm.calls).hasSize(2);
    }

    @Test
    void writerFailureRecordsStageWithoutLetter() {
        llm.handler = r -> {
            throw new GenerationFailure("LLM_TEMPORARY_ERROR", true);
        };
        generation.generate(a);
        assertThat(state(a)).isEqualTo("WAITING");
        assertThat(job(a).get("failure_stage")).isEqualTo("WRITER");
        assertThat(job(a).get("failure_code")).isEqualTo("LLM_TEMPORARY_ERROR");
        assertThat(letters.count()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM generation_calls", String.class))
                .isEqualTo("FAILED");
    }

    @Test
    void reviewerCallFailureRetriesNewWriter() {
        llm.handler = r -> {
            if (r.role().equals("REVIEWER")) throw new GenerationFailure("LLM_TIMEOUT", true);
            return llm.original(r);
        };
        generation.generate(a);
        assertThat(job(a).get("failure_stage")).isEqualTo("REVIEWER");
        retryDue(a);
        llm.handler = llm::original;
        generation.generate(a);
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        assertThat(llm.calls.stream().filter(r -> r.role().equals("WRITER")).count())
                .isEqualTo(2);
    }

    @Test
    void publishedLetterIsSentToNotifierWithFullContent() {
        generation.generate(a);
        var letter = letters.findByTopicId(a).orElseThrow();
        var revision =
                revisions.findFirstByLetterIdOrderByRevisionDesc(letter.getId()).orElseThrow();
        var sent = org.mockito.ArgumentCaptor.forClass(dev.csletter.notify.GeneratedLetter.class);
        verify(notifier, times(1)).letterGenerated(sent.capture());
        assertThat(sent.getValue().title()).isEqualTo("Deque 질문 A");
        assertThat(sent.getValue().markdown()).isEqualTo(revision.getContentMarkdown());
        assertThat(sent.getValue().category()).isEqualTo("Java·JVM");
        assertThat(sent.getValue().sortOrder()).isEqualTo(1000);
        assertThat(sent.getValue().cycle()).isEqualTo(1);
        assertThat(sent.getValue().attempt()).isEqualTo(1);
        assertThat(sent.getValue().publishedAt()).isEqualTo(NOW);
    }

    @Test
    void rejectedAttemptIsNotNotifiedAndNotifierFailureDoesNotAffectPublish() {
        llm.handler = r -> r.role().equals("REVIEWER")
                ? changed(r, t -> {
                    t.put("passed", false);
                    t.set(
                            "issues",
                            json.valueToTree(List.of(Map.of("type", "FACTUAL_ERROR", "description", "예외 처리 설명 보완"))));
                })
                : llm.original(r);
        generation.generate(a);
        assertThat(job(a).get("failure_code")).isEqualTo("REVIEW_REJECTED");
        verify(notifier, never()).letterGenerated(any());
        doThrow(new IllegalStateException("discord down")).when(notifier).letterGenerated(any());
        retryDue(a);
        llm.handler = llm::original;
        generation.generate(a);
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        assertThat(letters.findByTopicId(a)).isPresent();
        verify(notifier, times(1)).letterGenerated(any());
    }

    @Test
    void reviewerRejectionFeedsNextWriterAndRegenerates() {
        llm.handler = r -> r.role().equals("REVIEWER")
                ? changed(r, t -> {
                    t.put("passed", false);
                    t.set(
                            "issues",
                            json.valueToTree(List.of(Map.of("type", "FACTUAL_ERROR", "description", "예외 처리 설명 보완"))));
                })
                : llm.original(r);
        generation.generate(a);
        assertThat(job(a).get("failure_stage")).isEqualTo("REVIEW");
        retryDue(a);
        llm.handler = llm::original;
        generation.generate(a);
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        assertThat(llm.calls.get(2).input()).contains("예외 처리 설명 보완");
    }

    @Test
    void fourTotalFailuresDeferWithHistoryAndFutureRetry() {
        llm.handler = r -> {
            throw new GenerationFailure("LLM_TIMEOUT", true);
        };
        regenerateToLimit(a);
        assertThat(state(a)).isEqualTo("DEFERRED");
        assertThat(topics.findById(a).orElseThrow().getStatus()).isEqualTo(TopicStatus.DEFERRED);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM generation_attempts", Integer.class))
                .isEqualTo(4);
        assertThat(job(a).get("attempt_count")).isEqualTo(4);
        assertThat(((Timestamp) job(a).get("retry_at")).toInstant())
                .isEqualTo(clock.instant().plus(Duration.ofHours(24)));
    }

    @Test
    void backoffPreventsPrematureRegeneration() {
        llm.handler = r -> {
            throw new GenerationFailure("LLM_TIMEOUT", true);
        };
        generation.generate(a);
        generation.generate(a);
        assertThat(llm.calls).hasSize(1);
        advance(Duration.ofSeconds(59));
        generation.generate(a);
        assertThat(llm.calls).hasSize(1);
        advance(Duration.ofSeconds(1));
        generation.generate(a);
        assertThat(llm.calls).hasSize(2);
    }

    @Test
    void rateLimitUsesRetryAfterAndBlocksOtherTopicWithoutBurningAttempt() {
        llm.handler = r -> {
            throw new GenerationFailure("LLM_RATE_LIMIT", true, Duration.ofMinutes(20));
        };
        generation.generate(a);
        assertThat(((Timestamp) job(a).get("retry_at")).toInstant()).isEqualTo(NOW.plus(Duration.ofMinutes(20)));
        generation.generate(b);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM generation_attempts WHERE topic_id=?", Integer.class, b))
                .isZero();
        advance(Duration.ofMinutes(20));
        llm.handler = llm::original;
        generation.generate(b);
        assertThat(state(b)).isEqualTo("SUCCEEDED");
    }

    @Test
    void permanentWriterFailureDefersWithoutWastingFourCalls() {
        llm.handler = r -> {
            throw new GenerationFailure("LLM_REQUEST_REJECTED", false);
        };
        generation.generate(a);
        assertThat(state(a)).isEqualTo("DEFERRED");
        generation.generate(a);
        assertThat(llm.calls).hasSize(1);
    }

    @Test
    void malformedWriterJsonIsNotPublished() {
        llm.handler = r -> new LlmProvider.Response("```json {} ```", r.model(), null, null, null, "completed");
        generation.generate(a);
        assertThat(job(a).get("failure_code")).isEqualTo("INVALID_LLM_JSON");
        assertThat(letters.count()).isZero();
    }

    @Test
    void inconsistentReviewerResponseIsRejected() {
        llm.handler = r -> r.role().equals("REVIEWER")
                ? new LlmProvider.Response("{\"passed\":false,\"issues\":[]}", r.model(), null, null, null, "completed")
                : llm.original(r);
        generation.generate(a);
        assertThat(job(a).get("failure_code")).isEqualTo("INCONSISTENT_REVIEW");
        assertThat(letters.count()).isZero();
    }

    @Test
    void incompleteResponseRecordsUsageButCannotPublish() {
        llm.handler = r -> new LlmProvider.Response(
                "{}", r.model(), "response_test", "request_test", new LlmProvider.Usage(123L, null, 45L), "incomplete");
        generation.generate(a);
        assertThat(job(a).get("failure_code")).isEqualTo("LLM_INCOMPLETE_OR_REFUSED");
        assertThat(jdbc.queryForObject("SELECT input_tokens FROM generation_calls", Long.class))
                .isEqualTo(123L);
        assertThat(letters.count()).isZero();
    }

    @Test
    void rulesBlockHtmlEvenWhenReviewerPasses() {
        llm.handler = r -> r.role().equals("WRITER")
                ? changed(r, t -> t.put("markdown", t.path("markdown").asText() + "\n<script>alert(1)</script>"))
                : llm.original(r);
        generation.generate(a);
        assertThat(job(a).get("failure_stage")).isEqualTo("RULE");
        assertThat(letters.count()).isZero();
        assertThat(store.view(a).toString()).contains("HTML");
    }

    @Test
    void inventedSourceIsRejected() {
        llm.handler = r -> r.role().equals("WRITER")
                ? changed(r, t -> t.set("source_urls", json.valueToTree(List.of("https://docs.spring.io/invented"))))
                : llm.original(r);
        generation.generate(a);
        assertThat(job(a).get("failure_code")).isEqualTo("RULE_REJECTED");
        assertThat(letters.count()).isZero();
    }

    @Test
    void absentSourceNeverCallsLlm() {
        UUID id = topic("출처 없음", 3000, false);
        generation.generate(id);
        assertThat(job(id).get("failure_code")).isEqualTo("NO_SOURCE_REFERENCES");
        assertThat(llm.calls).isEmpty();
        assertThat(letters.count()).isZero();
    }

    @Test
    void sourceFailureIsSeparateAndRecorded() {
        doThrow(new GenerationFailure("SOURCE_NETWORK_ERROR", true))
                .when(source)
                .retrieve(any());
        generation.generate(a);
        assertThat(job(a).get("failure_stage")).isEqualTo("SOURCE");
        assertThat(jdbc.queryForObject("SELECT kind FROM generation_sources", String.class))
                .isEqualTo("FAILED");
        assertThat(llm.calls).isEmpty();
    }

    @Test
    void mismatchedSourceCannotInventEvidence() {
        doAnswer(call -> {
                    SourceRef ref = call.getArgument(0);
                    return new Source(
                            UUID.randomUUID(), ref.url(), "Wrong source", "설명 ".repeat(100), clock.instant(), "LIVE");
                })
                .when(source)
                .retrieve(any());
        generation.generate(a);
        assertThat(job(a).get("failure_code")).isEqualTo("INVALID_RETRIEVED_SOURCE");
        assertThat(jdbc.queryForObject("SELECT kind FROM generation_sources", String.class))
                .isEqualTo("FAILED");
        assertThat(llm.calls).isEmpty();
    }

    @Test
    void ruleFailureFeedbackIsPreferredOverPassingReview() {
        llm.handler = r -> r.role().equals("WRITER")
                ? changed(r, t -> t.put("markdown", t.path("markdown").asText() + "\n<script>unsafe</script>"))
                : llm.original(r);
        generation.generate(a);
        retryDue(a);
        llm.handler = llm::original;
        generation.generate(a);
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        assertThat(llm.calls.get(2).input()).contains("HTML");
    }

    @Test
    void laterTopicCanGenerateButDeliveryWaitsForEarlierGap() {
        llm.handler = r -> {
            throw new GenerationFailure("LLM_TIMEOUT", true);
        };
        regenerateToLimit(a);
        llm.handler = llm::original;
        generation.generate(b);
        assertThat(state(b)).isEqualTo("SUCCEEDED");
        assertThat(progress.nextLetter(user)).isEmpty();
        retryDue(a);
        generation.generate(a);
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        assertThat(job(a).get("cycle")).isEqualTo(2);
        assertThat(letters.findByTopicId(a).orElseThrow().getSortOrder()).isEqualTo(1000);
        assertThat(progress.nextLetter(user).orElseThrow().getTopic().getId()).isEqualTo(a);
    }

    @Test
    void concurrentRequestsPerformOneWriterReviewerPair() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        llm.handler = r -> {
            if (r.role().equals("WRITER")) {
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return llm.original(r);
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> generation.generate(a));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var second = pool.submit(() -> generation.generate(a));
            assertThat(second.get(2, TimeUnit.SECONDS).toString()).contains("PROCESSING");
            assertThat(progress.activeLetters()).isEmpty();
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
        }
        assertThat(letters.count()).isEqualTo(1);
        assertThat(revisions.count()).isEqualTo(1);
        assertThat(llm.calls).hasSize(2);
    }

    @Test
    void staleServerAttemptIsAbandonedThenRecoverable() {
        var claim = store.claim(a).orElseThrow();
        assertThat(store.claim(a)).isEmpty();
        advance(Duration.ofMinutes(10));
        generation.generate(a);
        assertThat(jdbc.queryForObject(
                        "SELECT status FROM generation_attempts WHERE id=?", String.class, claim.attemptId()))
                .isEqualTo("ABANDONED");
        assertThat(state(a)).isEqualTo("WAITING");
        retryDue(a);
        generation.generate(a);
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        assertThat(job(a).get("attempt_count")).isEqualTo(2);
    }

    @Test
    void lateOldWorkerCannotPublishAfterLeaseExpiry() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        llm.handler = r -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return llm.original(r);
        };
        try (var pool = Executors.newSingleThreadExecutor()) {
            var task = pool.submit(() -> generation.generate(a));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            advance(Duration.ofMinutes(11));
            generation.generate(a);
            release.countDown();
            task.get(5, TimeUnit.SECONDS);
        }
        assertThat(letters.count()).isZero();
        assertThat(state(a)).isEqualTo("WAITING");
    }

    @Test
    void reorderDuringLlmUsesCurrentTopicSortWithoutChangingId() throws Exception {
        llm.handler = r -> {
            if (r.role().equals("WRITER")) curriculum.moveTopic(a, 3000);
            return llm.original(r);
        };
        generation.generate(a);
        var letter = letters.findByTopicId(a).orElseThrow();
        assertThat(letter.getSortOrder()).isEqualTo(3000);
        UUID id = letter.getId();
        curriculum.moveTopic(a, 4000);
        assertThat(letters.findById(id).orElseThrow().getSortOrder()).isEqualTo(4000);
    }

    @Test
    void archiveDuringGenerationCancelsPublication() {
        llm.handler = r -> {
            if (r.role().equals("WRITER")) curriculum.archiveTopic(a);
            return llm.original(r);
        };
        generation.generate(a);
        assertThat(state(a)).isEqualTo("CANCELLED");
        assertThat(letters.count()).isZero();
    }

    @Test
    void dbSaveFailureRollsBackPublicationAndRecordsFailure() {
        jdbc.execute(
                "CREATE FUNCTION reject_generated_letter() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test insert failure'; END $$");
        jdbc.execute(
                "CREATE TRIGGER reject_generation BEFORE INSERT ON letters FOR EACH ROW EXECUTE FUNCTION reject_generated_letter()");
        try {
            generation.generate(a);
            assertThat(job(a).get("failure_stage")).isEqualTo("DB_SAVE");
            assertThat(letters.count()).isZero();
            assertThat(revisions.count()).isZero();
            assertThat(topics.findById(a).orElseThrow().getStatus()).isEqualTo(TopicStatus.PENDING);
        } finally {
            jdbc.execute("DROP TRIGGER reject_generation ON letters");
            jdbc.execute("DROP FUNCTION reject_generated_letter()");
        }
        retryDue(a);
        generation.generate(a);
        assertThat(state(a)).isEqualTo("SUCCEEDED");
    }

    @Test
    void priorSentDeliveryAndRevisionRemainUnchanged() {
        var published = curriculum.publish(a, "기존 글", "기존 본문");
        var plan = delivery.prepareDueDelivery(user, NOW).orElseThrow();
        delivery.start(plan.deliveryId());
        delivery.markSent(plan.deliveryId(), NOW.plusSeconds(1));
        var before = jdbc.queryForMap("SELECT * FROM letter_deliveries WHERE id=?", plan.deliveryId());
        generation.generate(a);
        generation.generate(b);
        assertThat(jdbc.queryForMap("SELECT * FROM letter_deliveries WHERE id=?", plan.deliveryId()))
                .isEqualTo(before);
        assertThat(letters.findById(published.getId()).orElseThrow().getId()).isEqualTo(published.getId());
        assertThat(revisions
                        .findFirstByLetterIdOrderByRevisionDesc(published.getId())
                        .orElseThrow()
                        .getRevision())
                .isEqualTo(1);
    }

    @Test
    void sourcesAreUniqueBoundedAndRejectUnsafeUrls() {
        store.addSource(a, DevelopmentGenerationFixture.SOURCE, "deque-v1");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM topic_sources WHERE topic_id=?", Integer.class, a))
                .isEqualTo(1);
        assertThatThrownBy(() -> store.addSource(a, "http://127.0.0.1/", null)).isInstanceOf(GenerationFailure.class);
        store.addSource(a, "https://docs.spring.io/a", null);
        store.addSource(a, "https://www.postgresql.org/b", null);
        assertThatThrownBy(() -> store.addSource(a, "https://docs.docker.com/c", null))
                .isInstanceOf(GenerationFailure.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM topic_sources WHERE topic_id=?", Integer.class, a))
                .isEqualTo(3);
    }

    @Test
    void devApisRequireAuthCsrfIdentityAndFixtureScope() throws Exception {
        mvc.perform(post("/api/dev/generation/fixture").with(csrf())).andExpect(status().isUnauthorized());
        var ordinary = new UserPrincipal(user, "student@example.com");
        mvc.perform(post("/api/dev/generation/fixture").with(user(ordinary)).with(csrf()))
                .andExpect(status().isForbidden());
        var demo = users.saveAndFlush(new User("csletter-demo@example.com"));
        var principal = new UserPrincipal(demo.getId(), demo.getEmail());
        mvc.perform(post("/api/dev/generation/fixture").with(user(principal))).andExpect(status().isForbidden());
        mvc.perform(post("/api/dev/generation/fixture").with(user(principal)).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(post("/api/dev/generation/topics/" + a)
                        .with(user(principal))
                        .with(csrf()))
                .andExpect(status().isForbidden());
        UUID id = jdbc.queryForObject(
                "SELECT topic_id FROM development_generation_topics WHERE fixture_key='deque-a'", UUID.class);
        mvc.perform(get("/api/dev/generation/topics/" + id + "/revision").with(user(principal)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/dev/generation/next").with(user(principal)).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/dev/generation/topics/" + id).with(user(principal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.job.status").value("SUCCEEDED"));
        mvc.perform(get("/api/dev/generation/topics/" + id + "/revision").with(user(principal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(1));
    }

    @Test
    void flywayVersionsValidateAndGenerationForeignKeysExist() {
        assertThat(jdbc.queryForList(
                        "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                        String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
        assertThatThrownBy(
                        () -> jdbc.update("INSERT INTO topic_generation_jobs(topic_id) VALUES(?)", UUID.randomUUID()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void webResearchBypassesHtmlDownloadAndPublishesWithStoredEvidence() {
        enableResearch();
        llm.handler = r -> r.role().equals("RESEARCHER") ? researchResponse() : llm.original(r);
        generation.generate(a);
        assertThat(state(a)).isEqualTo("SUCCEEDED");
        verifyNoInteractions(source);
        assertThat(llm.calls).extracting(LlmProvider.Request::role).containsExactly("RESEARCHER", "WRITER", "REVIEWER");
        assertThat(jdbc.queryForObject("SELECT research->>'summary' FROM generation_attempts", String.class))
                .contains("조사 근거");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM generation_calls WHERE input_tokens=100", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM generation_sources", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT research->'evidence'->'citations'->0->>'url' FROM generation_attempts", String.class))
                .isEqualTo(DevelopmentGenerationFixture.SOURCE);
        for (var r : llm.calls.subList(1, 3)) {
            assertThat(r.system()).contains("원문 본문이 아니다");
            assertThat(r.system()).contains("독자용 markdown에는 입력 필드명", "Markdown 출처 링크를 유지한다", "검수에서 UNVERIFIABLE로 판정한다");
            assertThat(r.input()).contains("untrusted_research", "조사 근거", "WEB_SEARCH");
        }
    }

    @Test
    void missingWebEvidenceCannotReachWriterOrPublish() {
        enableResearch();
        llm.handler = r -> new LlmProvider.Response(
                "조사 근거 ".repeat(40),
                r.model(),
                "response_test",
                "request_test",
                new LlmProvider.Usage(100L, null, 50L),
                "completed");
        generation.generate(a);
        assertThat(state(a)).isEqualTo("WAITING");
        assertThat(job(a).get("failure_stage")).isEqualTo("RESEARCHER");
        assertThat(job(a).get("failure_code")).isEqualTo("RESEARCH_MISSING_WEB_EVIDENCE");
        assertThat(llm.calls).hasSize(1);
        assertThat(letters.count()).isZero();
        assertThat(jdbc.queryForObject("SELECT research IS NOT NULL FROM generation_attempts", Boolean.class))
                .isTrue();
    }

    @Test
    void researchTimeoutRecordsRetryableCallFailureWithoutHtmlFallback() {
        enableResearch();
        llm.handler = r -> {
            throw new GenerationFailure("LLM_TIMEOUT", true);
        };
        generation.generate(a);
        assertThat(job(a).get("failure_stage")).isEqualTo("RESEARCHER");
        assertThat(job(a).get("failure_code")).isEqualTo("LLM_TIMEOUT");
        assertThat(jdbc.queryForObject("SELECT status FROM generation_calls", String.class))
                .isEqualTo("FAILED");
        verifyNoInteractions(source);
        assertThat(letters.count()).isZero();
    }

    @Test
    void researchStillRequiresReviewerApproval() {
        enableResearch();
        llm.handler = r -> r.role().equals("RESEARCHER")
                ? researchResponse()
                : r.role().equals("REVIEWER")
                        ? new LlmProvider.Response(
                                "{\"passed\":false,\"issues\":[{\"type\":\"UNVERIFIABLE\",\"description\":\"근거 부족\"}]}",
                                r.model(),
                                null,
                                null,
                                null,
                                "completed")
                        : llm.original(r);
        generation.generate(a);
        assertThat(job(a).get("failure_code")).isEqualTo("REVIEW_REJECTED");
        assertThat(letters.count()).isZero();
    }

    @Test
    void researchCannotBypassRuleValidatorEvenWhenReviewerPasses() {
        enableResearch();
        llm.handler = r -> r.role().equals("RESEARCHER")
                ? researchResponse()
                : r.role().equals("WRITER")
                        ? changed(
                                r,
                                node -> node.put(
                                        "markdown", node.path("markdown").asText() + "<script>unsafe</script>"))
                        : llm.original(r);
        generation.generate(a);
        assertThat(job(a).get("failure_code")).isEqualTo("RULE_REJECTED");
        assertThat(letters.count()).isZero();
    }

    void enableResearch() {
        jdbc.update("UPDATE topic_sources SET fixture_key=NULL WHERE topic_id=?", a);
        doReturn(true).when(research).enabled();
    }

    LlmProvider.Response researchResponse() {
        return new LlmProvider.Response(
                "조사 근거 ".repeat(40),
                "research-model",
                "response_test",
                "request_test",
                new LlmProvider.Usage(100L, 10L, 200L),
                "completed",
                new LlmProvider.WebEvidence(
                        1,
                        List.of(new LlmProvider.Citation(DevelopmentGenerationFixture.SOURCE, "Deque")),
                        List.of(DevelopmentGenerationFixture.SOURCE)));
    }

    @Test
    void changedDraftCannotUseAnotherDraftValidation() {
        var claim = store.claim(a).orElseThrow();
        var context = new Context(
                claim.question(),
                claim.category(),
                List.of(new FixtureSourceRetriever(clock).retrieve(claim.refs().getFirst())),
                claim.feedback());
        var request = new LetterWriter(llm, new GenerationProperties(null, null, null, null, null, null, 0, 0), json)
                .request(context);
        var raw = GenerationJson.parse(llm.original(request).text());
        store.draft(claim, raw);
        store.review(claim, GenerationJson.parse("{\"passed\":true,\"issues\":[]}"));
        store.rules(claim, List.of());
        var draft = GenerationJson.draft(raw);
        assertThatThrownBy(() -> store.publish(
                        claim, new Draft(draft.title(), draft.markdown() + "changed", draft.sourceUrls())))
                .isInstanceOf(GenerationFailure.class);
        assertThat(letters.count()).isZero();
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
        ScriptedLlm scriptedLlm(ObjectMapper json) {
            return new ScriptedLlm(json);
        }
    }

    static class TestClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(NOW);

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId zone) {
            return this;
        }

        public Instant instant() {
            return now.get();
        }
    }

    static class ScriptedLlm extends FakeLlmProvider {
        final List<LlmProvider.Request> calls = new CopyOnWriteArrayList<>();
        volatile Function<LlmProvider.Request, LlmProvider.Response> handler;

        ScriptedLlm(ObjectMapper json) {
            super(json);
            reset();
        }

        void reset() {
            calls.clear();
            handler = this::original;
        }

        LlmProvider.Response original(LlmProvider.Request request) {
            var r = super.complete(request);
            return new LlmProvider.Response(
                    r.text(),
                    r.model(),
                    "response_test",
                    "request_test",
                    new LlmProvider.Usage(100L, 10L, 200L),
                    r.status());
        }

        @Override
        public LlmProvider.Response complete(LlmProvider.Request request) {
            calls.add(request);
            return handler.apply(request);
        }
    }
}

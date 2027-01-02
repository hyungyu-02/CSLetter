package dev.csletter.subscription;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import dev.csletter.auth.UserPrincipal;
import dev.csletter.curriculum.*;
import dev.csletter.delivery.*;
import dev.csletter.user.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Import(SubscriptionApiIntegrationTest.TimeConfig.class)
class SubscriptionApiIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17").withDatabaseName("csletter_subscription_test");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    private static final String API = "/api/me/subscription";
    private static final Instant MONDAY = Instant.parse("2026-10-11T23:00:00Z");

    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    SubscriptionService service;

    @Autowired
    TestClock clock;

    @Autowired
    TopicRepository topics;

    @Autowired
    CurriculumService curriculum;

    @Autowired
    DeliveryService delivery;

    @Autowired
    ProgressService progress;

    private UserPrincipal owner;

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_suppressions, email_provider_events, delivery_dispatches, email_provider_limits, development_mail_users, auth_tokens, auth_rate_limits, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users");
        clock.set(MONDAY.minusSeconds(60));
        owner = account("owner@example.com");
    }

    private UserPrincipal account(String email) {
        var user = users.saveAndFlush(new User(email));
        jdbc.update(
                "UPDATE users SET email_verified_at = ? WHERE id = ?",
                java.sql.Timestamp.from(clock.instant()),
                user.getId());
        return new UserPrincipal(user.getId(), email);
    }

    private ResultActions as(UserPrincipal principal, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(user(principal)).with(csrf()));
    }

    private ResultActions asOwner(MockHttpServletRequestBuilder request) throws Exception {
        return as(owner, request);
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        if (request.buildRequest(new org.springframework.mock.web.MockServletContext())
                        .getMethod()
                        .equals("POST")
                && body.startsWith("{")) body = "{\"consent\":true," + body.substring(1);
        return request.contentType("application/json").content(body);
    }

    private void subscribe() throws Exception {
        asOwner(json(post(API), "{\"weekdays\":[\"MONDAY\",\"WEDNESDAY\",\"FRIDAY\"]}"))
                .andExpect(status().isCreated());
    }

    private List<Map<String, Object>> scheduleRows() {
        return jdbc.queryForList("SELECT * FROM subscription_schedules ORDER BY weekday");
    }

    private List<Map<String, Object>> deliveryRows() {
        return jdbc.queryForList("SELECT * FROM letter_deliveries ORDER BY id");
    }

    private Letter letter(String title, long order) {
        var topic = topics.saveAndFlush(new Topic("컴퓨터 구조·자료구조", title + " 질문", order));
        return curriculum.publish(topic.getId(), title, "설명");
    }

    @Test
    void unauthenticatedCannotAccessAnyApi() throws Exception {
        for (var request :
                List.of(get(API), post(API), put(API + "/schedule"), patch(API + "/pause"), patch(API + "/resume"))) {
            mvc.perform(request.with(csrf()))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isZero();
    }

    @Test
    void modifyingApisRequireCsrf() throws Exception {
        subscribe();
        for (var request : List.of(post(API), put(API + "/schedule"), patch(API + "/pause"), patch(API + "/resume"))) {
            mvc.perform(request.with(user(owner)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        assertThat(service.get(owner.userId()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    @Test
    void signupAloneHasNoSubscription() throws Exception {
        asOwner(get(API))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_NOT_FOUND"));
    }

    @Test
    void createsActiveAndStoresSortedDays() throws Exception {
        asOwner(json(post(API), "{\"weekdays\":[\"FRIDAY\",\"MONDAY\",\"WEDNESDAY\"]}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", API))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.weekdays[0]").value("MONDAY"))
                .andExpect(jsonPath("$.timeZone").value("Asia/Seoul"))
                .andExpect(jsonPath("$.sendTime").value("08:00:00"));
        asOwner(get(API))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.weekdays.length()").value(3));
        assertThat(scheduleRows())
                .extracting(row -> row.get("weekday"))
                .containsExactly("FRIDAY", "MONDAY", "WEDNESDAY");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}",
                "{\"weekdays\":null}",
                "{\"weekdays\":[]}",
                "{\"weekdays\":[\"SATURDAY\"]}",
                "{\"weekdays\":[\"SUNDAY\"]}",
                "{\"weekdays\":[\"MONDAY\",\"MONDAY\"]}",
                "{\"weekdays\":[null]}",
                "{\"weekdays\":[\"MON\"]}",
                "{\"weekdays\":[1]}",
                "{broken}",
                "{\"weekdays\":[\"MONDAY\",\"TUESDAY\",\"WEDNESDAY\",\"THURSDAY\",\"FRIDAY\",\"MONDAY\"]}",
                "{\"weekdays\":[\"MONDAY\"],\"status\":\"ARCHIVED\"}",
                "{\"weekdays\":[\"MONDAY\"],\"userId\":\"spoof\"}"
            })
    void rejectsInvalidCreation(String body) throws Exception {
        asOwner(json(post(API), body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SUBSCRIPTION_SCHEDULE"));
        assertThat(scheduleRows()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isZero();
    }

    @Test
    void acceptsOneToThreeDaysAndRejectsFour() throws Exception {
        String four = "{\"weekdays\":[\"MONDAY\",\"TUESDAY\",\"WEDNESDAY\",\"THURSDAY\"]}";
        asOwner(json(post(API), four))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_SUBSCRIPTION_SCHEDULE"));
        asOwner(json(post(API), "{\"weekdays\":[\"MONDAY\"]}")).andExpect(status().isCreated());
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"MONDAY\",\"TUESDAY\",\"WEDNESDAY\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.weekdays.length()").value(3));
        asOwner(json(put(API + "/schedule"), four)).andExpect(status().isBadRequest());
        assertThat(scheduleRows()).hasSize(3);
    }

    @Test
    void scheduleChosenBeforeTheLimitKeepsWorkingUntilItIsChanged() throws Exception {
        asOwner(json(post(API), "{\"weekdays\":[\"MONDAY\"]}")).andExpect(status().isCreated());
        jdbc.update(
                "INSERT INTO subscription_schedules SELECT gen_random_uuid(),s.id,d,now() FROM subscriptions s, unnest(ARRAY['TUESDAY','WEDNESDAY','THURSDAY','FRIDAY']) d");
        asOwner(patch(API + "/pause")).andExpect(status().isOk());
        asOwner(patch(API + "/resume"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.weekdays.length()").value(5));
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"MONDAY\",\"FRIDAY\"]}"))
                .andExpect(status().isOk());
        assertThat(scheduleRows()).hasSize(2);
    }

    @Test
    void duplicateCreationDoesNotOverwritePausedSubscription() throws Exception {
        subscribe();
        asOwner(patch(API + "/pause")).andExpect(status().isOk());
        var before = scheduleRows();
        asOwner(json(post(API), "{\"weekdays\":[\"TUESDAY\"]}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_ALREADY_EXISTS"));
        assertThat(scheduleRows()).isEqualTo(before);
        assertThat(service.get(owner.userId()).status()).isEqualTo(SubscriptionStatus.PAUSED);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void replacesDaysAtomicallyIncludingOverlap() throws Exception {
        subscribe();
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"WEDNESDAY\",\"THURSDAY\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.weekdays[0]").value("WEDNESDAY"));
        assertThat(scheduleRows()).extracting(row -> row.get("weekday")).containsExactly("THURSDAY", "WEDNESDAY");
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"MONDAY\",\"WEDNESDAY\"]}"))
                .andExpect(status().isOk());
        assertThat(scheduleRows()).hasSize(2);
    }

    @Test
    void invalidUpdateRollsBackEntireSelection() throws Exception {
        subscribe();
        var before = scheduleRows();
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"TUESDAY\",\"TUESDAY\"]}"))
                .andExpect(status().isBadRequest());
        assertThat(scheduleRows()).isEqualTo(before);
    }

    @Test
    void sameSelectionAndRepeatedStateActionsAreIdempotent() throws Exception {
        subscribe();
        var before = service.get(owner.userId());
        var rows = scheduleRows();
        clock.set(MONDAY.plusSeconds(10));
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"FRIDAY\",\"WEDNESDAY\",\"MONDAY\"]}"))
                .andExpect(status().isOk());
        asOwner(patch(API + "/resume")).andExpect(status().isOk());
        assertThat(service.get(owner.userId())).isEqualTo(before);
        for (int i = 0; i < 3; i++)
            asOwner(patch(API + "/pause"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PAUSED"));
        assertThat(service.isDue(owner.userId(), MONDAY.plus(Duration.ofDays(2))))
                .isFalse();
        asOwner(patch(API + "/resume"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        var resumed = service.get(owner.userId());
        clock.set(MONDAY.plus(Duration.ofDays(1)));
        asOwner(patch(API + "/resume")).andExpect(status().isOk());
        assertThat(service.get(owner.userId())).isEqualTo(resumed);
        assertThat(scheduleRows()).isEqualTo(rows);
    }

    @Test
    void missingSubscriptionMutationsReturn404() throws Exception {
        for (var request : List.of(
                json(put(API + "/schedule"), "{\"weekdays\":[\"MONDAY\"]}"),
                patch(API + "/pause"),
                patch(API + "/resume"))) {
            asOwner(request)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("SUBSCRIPTION_NOT_FOUND"));
        }
    }

    @Test
    void ownerIsTakenOnlyFromPrincipal() throws Exception {
        subscribe();
        var other = account("other@example.com");
        as(other, json(post(API), "{\"weekdays\":[\"TUESDAY\"]}")).andExpect(status().isCreated());
        var original = service.get(other.userId());
        asOwner(get(API).param("userId", other.userId().toString())
                        .header("X-User-Id", other.userId().toString()))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.id").value(service.get(owner.userId()).id().toString()));
        asOwner(patch(API + "/pause").param("userId", other.userId().toString()))
                .andExpect(status().isOk());
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"THURSDAY\"]}")
                        .param("userId", other.userId().toString()))
                .andExpect(status().isOk());
        assertThat(service.get(other.userId())).isEqualTo(original);
        as(other, get(API)).andExpect(jsonPath("$.weekdays[0]").value("TUESDAY"));
    }

    @Test
    void concurrentCreationHasOneWinner() throws Exception {
        var statuses = parallel(() -> asOwner(json(post(API), "{\"weekdays\":[\"MONDAY\",\"TUESDAY\"]}"))
                .andReturn()
                .getResponse()
                .getStatus());
        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isEqualTo(1);
        assertThat(scheduleRows()).hasSize(2);
    }

    @Test
    void concurrentScheduleReplacementNeverMixesSelections() throws Exception {
        subscribe();
        var barrier = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var futures = List.of(
                            "{\"weekdays\":[\"MONDAY\",\"TUESDAY\"]}", "{\"weekdays\":[\"TUESDAY\",\"WEDNESDAY\"]}")
                    .stream()
                    .map(body -> pool.submit(() -> {
                        barrier.await();
                        return asOwner(json(put(API + "/schedule"), body))
                                .andReturn()
                                .getResponse()
                                .getStatus();
                    }))
                    .toList();
            barrier.countDown();
            for (var future : futures)
                assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo(200);
        }
        assertThat(service.get(owner.userId()).weekdays())
                .isIn(List.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY), List.of(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY));
        assertThat(scheduleRows()).hasSize(2);
    }

    @Test
    void concurrentPauseAndResumeKeepRecordsValid() throws Exception {
        subscribe();
        var before = scheduleRows();
        assertThat(parallel(() ->
                        asOwner(patch(API + "/pause")).andReturn().getResponse().getStatus()))
                .containsExactly(200, 200);
        assertThat(parallel(() -> asOwner(patch(API + "/resume"))
                        .andReturn()
                        .getResponse()
                        .getStatus()))
                .containsExactly(200, 200);
        assertThat(service.get(owner.userId()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(scheduleRows()).isEqualTo(before);
    }

    private <T> List<T> parallel(Callable<T> task) throws Exception {
        var barrier = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> {
                barrier.await();
                return task.call();
            });
            var b = pool.submit(() -> {
                barrier.await();
                return task.call();
            });
            barrier.countDown();
            return List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void settingsPreserveSentAndFailedDeliveryAndNextProgress() throws Exception {
        subscribe();
        var a = letter("A", 1000);
        letter("B", 2000);
        var sent = delivery.prepareDueDelivery(owner.userId(), MONDAY).orElseThrow();
        delivery.start(sent.deliveryId());
        delivery.markSent(sent.deliveryId(), MONDAY.plusSeconds(1));
        var failed = delivery.prepareDueDelivery(owner.userId(), MONDAY.plus(Duration.ofDays(2)))
                .orElseThrow();
        delivery.start(failed.deliveryId());
        delivery.markFailed(failed.deliveryId(), "TEST_FAILURE");
        var history = deliveryRows();
        var next = progress.nextLetter(owner.userId()).orElseThrow().getId();
        clock.set(MONDAY.plus(Duration.ofDays(2)).plusSeconds(10));
        asOwner(patch(API + "/pause")).andExpect(status().isOk());
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"TUESDAY\",\"THURSDAY\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"));
        assertThat(deliveryRows()).isEqualTo(history);
        asOwner(patch(API + "/resume")).andExpect(status().isOk());
        assertThat(deliveryRows()).isEqualTo(history);
        assertThat(progress.nextLetter(owner.userId()).orElseThrow().getId()).isEqualTo(next);
        assertThat(progress.sentLetters(owner.userId()))
                .extracting(row -> row.getLetter().getId())
                .containsExactly(a.getId());
        assertThat(delivery.prepareDueDelivery(owner.userId(), MONDAY.plus(Duration.ofDays(3)))
                        .orElseThrow()
                        .deliveryId())
                .isEqualTo(failed.deliveryId());
    }

    @Test
    void creationAndChangesNeverIncludePastOrCurrentSlot() throws Exception {
        clock.set(MONDAY);
        subscribe();
        assertThat(service.isDue(owner.userId(), MONDAY)).isFalse();
        assertThat(service.isDue(owner.userId(), MONDAY.plus(Duration.ofDays(2))))
                .isTrue();
        clock.set(MONDAY.plus(Duration.ofDays(1)));
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"MONDAY\",\"TUESDAY\"]}"))
                .andExpect(status().isOk());
        assertThat(service.isDue(owner.userId(), MONDAY)).isFalse();
        assertThat(service.isDue(owner.userId(), MONDAY.plus(Duration.ofDays(1))))
                .isFalse();
        assertThat(service.isDue(owner.userId(), MONDAY.plus(Duration.ofDays(7))))
                .isTrue();
        asOwner(patch(API + "/pause")).andExpect(status().isOk());
        clock.set(MONDAY.plus(Duration.ofDays(7)));
        asOwner(patch(API + "/resume")).andExpect(status().isOk());
        assertThat(service.isDue(owner.userId(), MONDAY.plus(Duration.ofDays(7))))
                .isFalse();
        assertThat(service.isDue(owner.userId(), MONDAY.plus(Duration.ofDays(8))))
                .isTrue();
    }

    @Test
    void changedSettingsStopUnstartedDeliveryButKeepItsHistory() throws Exception {
        subscribe();
        letter("A", 1000);
        var plan = delivery.prepareDueDelivery(owner.userId(), MONDAY).orElseThrow();
        var history = deliveryRows();
        clock.set(MONDAY.plusSeconds(1));
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"TUESDAY\"]}")).andExpect(status().isOk());
        assertThatIllegalStateException().isThrownBy(() -> delivery.start(plan.deliveryId()));
        assertThat(deliveryRows()).isEqualTo(history);
        assertThat(delivery.prepareDueDelivery(owner.userId(), MONDAY.plus(Duration.ofDays(1)))
                        .orElseThrow()
                        .deliveryId())
                .isEqualTo(plan.deliveryId());
    }

    @Test
    void identicalScheduleSaveDoesNotCancelPreparedDelivery() throws Exception {
        subscribe();
        letter("A", 1000);
        var plan = delivery.prepareDueDelivery(owner.userId(), MONDAY).orElseThrow();
        clock.set(MONDAY.plusSeconds(1));
        asOwner(json(put(API + "/schedule"), "{\"weekdays\":[\"FRIDAY\",\"MONDAY\",\"WEDNESDAY\"]}"))
                .andExpect(status().isOk());
        delivery.start(plan.deliveryId());
        assertThat(deliveryRows().getFirst().get("status")).isEqualTo("PROCESSING");
    }

    @Test
    void repeatedPauseResumeCyclesPreserveHistoryAndAllowProcessingResult() throws Exception {
        subscribe();
        letter("A", 1000);
        var plan = delivery.prepareDueDelivery(owner.userId(), MONDAY).orElseThrow();
        delivery.start(plan.deliveryId());
        var before = deliveryRows();
        var days = scheduleRows();
        for (int i = 1; i <= 3; i++) {
            clock.set(MONDAY.plusSeconds(i));
            asOwner(patch(API + "/pause"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PAUSED"));
            asOwner(patch(API + "/resume"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ACTIVE"));
            assertThat(deliveryRows()).isEqualTo(before);
            assertThat(scheduleRows()).isEqualTo(days);
        }
        asOwner(patch(API + "/pause")).andExpect(status().isOk());
        delivery.markSent(plan.deliveryId(), MONDAY.plusSeconds(4));
        assertThat(deliveryRows().getFirst().get("status")).isEqualTo("SENT");
        assertThat(service.get(owner.userId()).status()).isEqualTo(SubscriptionStatus.PAUSED);
    }

    @Test
    void migrationAndJpaUseExistingSchema() {
        assertThat(jdbc.queryForList(
                        "SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank",
                        String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
    }

    @TestConfiguration
    static class TimeConfig {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    static class TestClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(MONDAY);

        void set(Instant value) {
            now.set(value);
        }

        @Override
        public Instant instant() {
            return now.get();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(instant(), zone);
        }
    }
}

package dev.csletter.mvp;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.auth.*;
import dev.csletter.curriculum.*;
import dev.csletter.delivery.*;
import dev.csletter.email.*;
import dev.csletter.generation.*;
import dev.csletter.subscription.*;
import dev.csletter.user.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
        properties = {
            "csletter.email.link-secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "csletter.email.min-interval-millis=0",
            "csletter.generation.calls-enabled=true",
            "csletter.generation.daily-call-limit=2"
        })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Import(MvpIntegrationTest.Config.class)
class MvpIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
    }

    static final Instant MONDAY = Instant.parse("2026-11-01T23:00:00Z");

    static class TestClock extends Clock {
        AtomicReference<Instant> now = new AtomicReference<>(MONDAY);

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

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }

        @Bean
        @Primary
        LetterMailProvider fakeMail() {
            return new LetterMailProvider() {
                public String name() {
                    return "resend";
                }

                public boolean supportsIdempotency() {
                    return true;
                }

                public ProviderResult send(String payload, String key) {
                    return ProviderResult.accepted("fake-" + key.substring(key.lastIndexOf('/') + 1));
                }
            };
        }
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    SubscriptionService subscriptions;

    @Autowired
    TopicRepository topics;

    @Autowired
    CurriculumService curriculum;

    @Autowired
    LetterDispatchService dispatch;

    @Autowired
    DispatchStore dispatches;

    @Autowired
    AccountDeletionService accounts;

    @Autowired
    RecipientPolicy recipients;

    @Autowired
    AuthMailStore authMail;

    @Autowired
    LlmCallBudget budget;

    @Autowired
    dev.csletter.settings.RuntimeSettings settings;

    @Autowired
    TestClock clock;

    @Autowired
    PrivacyMaintenance maintenance;

    @Autowired
    CurriculumImporter importer;

    @Autowired
    ObjectMapper json;

    UserPrincipal owner;

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_suppressions, email_provider_events, delivery_dispatches, email_provider_limits, development_mail_users, auth_tokens, auth_rate_limits, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users");
        clock.now.set(MONDAY);
        owner = account("owner@example.com");
    }

    UserPrincipal account(String email) {
        var u = users.saveAndFlush(new User(email));
        jdbc.update(
                "UPDATE users SET email_verified_at=? WHERE id=?", Timestamp.from(MONDAY.minusSeconds(1)), u.getId());
        return new UserPrincipal(u.getId(), email);
    }

    String authToken(String email) {
        String hash = RecipientPolicy.hash(UUID.randomUUID() + "@test.invalid");
        jdbc.update(
                "INSERT INTO auth_tokens(token_hash,email,created_at,expires_at,privacy_version) VALUES(?,?,?,?,?)",
                hash,
                email,
                Timestamp.from(clock.instant()),
                Timestamp.from(clock.instant().plusSeconds(600)),
                PrivacyNotice.VERSION);
        return hash;
    }

    UUID sent() {
        subscriptions.create(owner.userId(), List.of(DayOfWeek.MONDAY));
        jdbc.update(
                "UPDATE subscriptions SET schedule_changed_at=? WHERE user_id=?",
                Timestamp.from(MONDAY.minusSeconds(1)),
                owner.userId());
        var topic = topics.saveAndFlush(new Topic("자료구조", "배열이란?", 1000));
        curriculum.publish(topic.getId(), "배열", "설명");
        return dispatch.sendDue(owner.userId(), MONDAY).orElseThrow().deliveryId();
    }

    @Test
    void publicEntryAndPrivacyAreAccessibleWithoutLogin() throws Exception {
        for (String path :
                List.of("/", "/sample.html", "/privacy.html", "/auth/session.js", "/api/public/service-info"))
            mvc.perform(get(path)).andExpect(status().isOk());
    }

    @Test
    void brandAssetsAreAccessibleWithoutLogin() throws Exception {
        for (String path : List.of(
                "/favicon.ico",
                "/brand/logo-mark.svg",
                "/brand/apple-touch-icon.png",
                "/brand/logo-lockup@2x.png",
                "/brand/og-image.png")) mvc.perform(get(path)).andExpect(status().isOk());
    }

    @Test
    void ordinaryUsersCannotReadMetrics() throws Exception {
        mvc.perform(get("/actuator/metrics").with(user(owner))).andExpect(status().isForbidden());
        mvc.perform(get("/actuator/metrics/jvm.memory.used").with(user(owner))).andExpect(status().isForbidden());
        // 관리 포트를 분리하지 않은 구성에서는 Prometheus 스크레이프도 막습니다.
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/prometheus").with(user(owner))).andExpect(status().isForbidden());
    }

    @Test
    void subscriptionRequiresSeparateConsent() throws Exception {
        mvc.perform(post("/api/me/subscription")
                        .with(user(owner))
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"weekdays\":[\"MONDAY\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_CONSENT_REQUIRED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isZero();
    }

    @Test
    void subscriptionConsentVersionAndTimeAreSaved() throws Exception {
        mvc.perform(post("/api/me/subscription")
                        .with(user(owner))
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"weekdays\":[\"MONDAY\"],\"consent\":true}"))
                .andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT consent_version FROM subscriptions", String.class))
                .isEqualTo(PrivacyNotice.VERSION);
        assertThat(jdbc.queryForObject("SELECT consented_at FROM subscriptions", Timestamp.class)
                        .toInstant())
                .isEqualTo(MONDAY);
    }

    @Test
    void withdrawalRequiresLogin() throws Exception {
        mvc.perform(delete("/api/me")
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"confirmation\":\"DELETE\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void withdrawalRequiresCsrf() throws Exception {
        mvc.perform(delete("/api/me")
                        .with(user(owner))
                        .contentType("application/json")
                        .content("{\"confirmation\":\"DELETE\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void withdrawalRequiresExplicitConfirmation() throws Exception {
        mvc.perform(delete("/api/me")
                        .with(user(owner))
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"confirmation\":\"no\"}"))
                .andExpect(status().isBadRequest());
        assertThat(users.existsById(owner.userId())).isTrue();
    }

    @Test
    void withdrawalDeletesPersonalRelationshipsButKeepsContentAndOtherUser() throws Exception {
        UUID id = sent();
        var other = account("other@example.com");
        subscriptions.create(other.userId(), List.of(DayOfWeek.TUESDAY));
        UUID mail = authMail.begin(owner.email(), authToken(owner.email())).orElseThrow();
        authMail.finish(mail, "auth-msg");
        jdbc.update(
                "INSERT INTO auth_tokens(token_hash,email,created_at,expires_at) VALUES(?,?,?,?)",
                "a".repeat(64),
                owner.email(),
                Timestamp.from(MONDAY),
                Timestamp.from(MONDAY.plusSeconds(600)));
        UUID run = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO scheduled_job_runs(id,kind,slot_date,slot_at,status,started_at,resume_at) VALUES(?,'DELIVERY','2026-11-02',?,'RUNNING',?,?)",
                run,
                Timestamp.from(MONDAY),
                Timestamp.from(MONDAY),
                Timestamp.from(MONDAY));
        jdbc.update(
                "INSERT INTO scheduled_delivery_targets(run_id,user_id,retry_at,delivery_id) VALUES(?,?,?,?)",
                run,
                owner.userId(),
                Timestamp.from(MONDAY),
                id);
        mvc.perform(delete("/api/me")
                        .with(user(owner))
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"confirmation\":\"DELETE\"}"))
                .andExpect(status().isNoContent())
                .andExpect(cookie().maxAge("CSLETTER_SESSION", 0));
        for (String table : List.of(
                "auth_tokens",
                "auth_mail_requests",
                "letter_deliveries",
                "delivery_dispatches",
                "scheduled_delivery_targets"))
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class))
                    .as(table)
                    .isZero();
        assertThat(users.existsById(owner.userId())).isFalse();
        assertThat(users.existsById(other.userId())).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letters", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void oldSessionCannotActAfterWithdrawalEvenAfterRejoining() throws Exception {
        accounts.delete(owner.userId());
        account(owner.email());
        mvc.perform(get("/api/me/subscription").with(user(owner))).andExpect(status().isUnauthorized());
    }

    @Test
    void inFlightMailMakesWithdrawalRetryableInsteadOfDeletingItsState() throws Exception {
        UUID id = sent();
        jdbc.update(
                "UPDATE delivery_dispatches SET lease_token=?,started_at=? WHERE delivery_id=?",
                UUID.randomUUID(),
                Timestamp.from(MONDAY),
                id);
        mvc.perform(delete("/api/me")
                        .with(user(owner))
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"confirmation\":\"DELETE\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNT_BUSY"));
        assertThat(users.existsById(owner.userId())).isTrue();
    }

    @Test
    void authInFlightAlsoBlocksWithdrawalUntilFinished() {
        assertThat(authMail.begin(owner.email(), "missing-token")).isEmpty();
        UUID id = authMail.begin(owner.email(), authToken(owner.email())).orElseThrow();
        assertThatThrownBy(() -> accounts.delete(owner.userId())).hasMessage("ACCOUNT_BUSY");
        authMail.finish(id, null);
        accounts.delete(owner.userId());
        assertThat(users.existsById(owner.userId())).isFalse();
        assertThat(authMail.begin(owner.email(), "deleted-token")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_mail_requests", Integer.class))
                .isZero();
    }

    @Test
    void maintenanceCommitsIndependentCleanupBeforeLaterStatementFailure() {
        UUID id = sent();
        authToken(owner.email());
        clock.now.set(MONDAY.plus(Duration.ofDays(31)));
        jdbc.execute(
                "CREATE FUNCTION fail_payload_cleanup_test() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'test cleanup failure'; END $$");
        jdbc.execute(
                "CREATE TRIGGER fail_payload_cleanup BEFORE UPDATE ON delivery_dispatches FOR EACH ROW EXECUTE FUNCTION fail_payload_cleanup_test()");
        try {
            assertThatThrownBy(maintenance::clean).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_tokens", Integer.class))
                    .isZero();
            assertThat(jdbc.queryForObject(
                            "SELECT payload::text FROM delivery_dispatches WHERE delivery_id=?", String.class, id))
                    .isNotEqualTo("{}");
        } finally {
            jdbc.execute("DROP TRIGGER fail_payload_cleanup ON delivery_dispatches");
            jdbc.execute("DROP FUNCTION fail_payload_cleanup_test()");
        }
        maintenance.clean();
        assertThat(jdbc.queryForObject(
                        "SELECT payload::text FROM delivery_dispatches WHERE delivery_id=?", String.class, id))
                .isEqualTo("{}");
    }

    @Test
    void hardBounceFingerprintSurvivesWithdrawalAndPreventsRejoinMail() {
        recipients.suppress(owner.email(), "BOUNCED");
        accounts.delete(owner.userId());
        account(owner.email());
        assertThat(recipients.blocked(owner.email())).isTrue();
        assertThat(authMail.begin(owner.email(), authToken(owner.email()))).isEmpty();
        clock.now.set(MONDAY.plus(Duration.ofDays(91)));
        maintenance.clean();
        assertThat(recipients.blocked(owner.email())).isFalse();
    }

    @Test
    void authBounceUsesHashAndPausesSubscriptionWithoutCreatingLearningHistory() {
        subscriptions.create(owner.userId(), List.of(DayOfWeek.MONDAY));
        UUID id = authMail.begin(owner.email(), authToken(owner.email())).orElseThrow();
        dispatches.event("auth-event", "auth-msg", "email.bounced", MONDAY, true, null);
        dispatches.event("auth-delivered", "auth-msg", "email.delivered", MONDAY.plusSeconds(1), false, null);
        authMail.event("auth-msg", id);
        assertThat(recipients.blocked(owner.email())).isTrue();
        assertThat(subscriptions.get(owner.userId()).status()).isEqualTo(SubscriptionStatus.PAUSED);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_deliveries", Integer.class))
                .isZero();
        var expiration = jdbc.queryForObject("SELECT expires_at FROM recipient_suppressions", Timestamp.class);
        clock.now.set(MONDAY.plusSeconds(60));
        authMail.event("auth-msg", id);
        assertThat(jdbc.queryForObject("SELECT expires_at FROM recipient_suppressions", Timestamp.class))
                .isEqualTo(expiration);
    }

    @Test
    void authEventWithoutTagIsReplayedAfterMessageIdIsSaved() {
        subscriptions.create(owner.userId(), List.of(DayOfWeek.MONDAY));
        UUID id = authMail.begin(owner.email(), authToken(owner.email())).orElseThrow();
        dispatches.event("auth-early", "auth-early-msg", "email.bounced", MONDAY, true, null);
        authMail.event("auth-early-msg", null);
        assertThat(recipients.blocked(owner.email())).isFalse();
        authMail.finish(id, "auth-early-msg");
        authMail.event("auth-early-msg", id);
        assertThat(recipients.blocked(owner.email())).isTrue();
        assertThat(subscriptions.get(owner.userId()).status()).isEqualTo(SubscriptionStatus.PAUSED);
        assertThat(jdbc.queryForObject(
                        "SELECT processed_at FROM email_provider_events WHERE event_id='auth-early'", Timestamp.class))
                .isNotNull();
    }

    @Test
    void authWebhookWaitingForUserDoesNotLockEventsBeforeAccountDeletion() throws Exception {
        UUID id = authMail.begin(owner.email(), authToken(owner.email())).orElseThrow();
        authMail.finish(id, "auth-lock-msg");
        dispatches.event("auth-lock-event", "auth-lock-msg", "email.bounced", MONDAY, true, null);
        try (var connection =
                java.sql.DriverManager.getConnection(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword())) {
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute("SET LOCAL lock_timeout='2s'");
            }
            try (var lock = connection.prepareStatement("SELECT id FROM users WHERE id=? FOR UPDATE")) {
                lock.setObject(1, owner.userId());
                lock.execute();
            }
            var pool = Executors.newSingleThreadExecutor();
            try {
                var event = pool.submit(() -> authMail.event("auth-lock-msg", id));
                org.awaitility.Awaitility.await()
                        .atMost(Duration.ofSeconds(5))
                        .until(() -> jdbc.queryForObject(
                                        "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type='Lock' AND query LIKE '%FROM users%'",
                                        Integer.class)
                                > 0);
                // 탈퇴와 같은 사용자 → 이벤트 순서가 서로 기다리지 않아야 합니다. 실제 삭제는 롤백합니다.
                try (var deletion =
                        connection.prepareStatement("DELETE FROM email_provider_events WHERE message_id=?")) {
                    deletion.setString(1, "auth-lock-msg");
                    assertThat(deletion.executeUpdate()).isEqualTo(1);
                }
                connection.rollback();
                event.get(10, TimeUnit.SECONDS);
                assertThat(recipients.blocked(owner.email())).isTrue();
            } finally {
                connection.rollback();
                pool.shutdownNow();
            }
        }
    }

    @Test
    void hashSuppressionPausesOnlyMatchingUser() {
        var other = account("other@example.com");
        subscriptions.create(owner.userId(), List.of(DayOfWeek.MONDAY));
        subscriptions.create(other.userId(), List.of(DayOfWeek.MONDAY));
        recipients.suppressHash(RecipientPolicy.hash(owner.email()), "COMPLAINED");
        assertThat(subscriptions.get(owner.userId()).status()).isEqualTo(SubscriptionStatus.PAUSED);
        assertThat(subscriptions.get(other.userId()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(recipients.blocked(other.email())).isFalse();
    }

    @Test
    void dailyLimitIsAtomicAndSurvivesNewServiceInstance() throws Exception {
        try (var pool = Executors.newFixedThreadPool(6)) {
            var tasks = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 6; i++)
                tasks.add(pool.submit(() -> {
                    try {
                        budget.reserve();
                        return true;
                    } catch (GenerationFailure e) {
                        return false;
                    }
                }));
            int accepted = 0;
            for (var f : tasks) if (f.get()) accepted++;
            assertThat(accepted).isEqualTo(2);
        }
        assertThatThrownBy(() -> new LlmCallBudget(jdbc, clock, true, 2, settings).reserve())
                .hasMessage("LLM_DAILY_LIMIT");
    }

    @Test
    void limitResetsAtKstMidnightNotUtcMidnight() {
        clock.now.set(Instant.parse("2026-11-02T14:59:59Z"));
        budget.reserve();
        budget.reserve();
        assertThatThrownBy(budget::reserve).hasMessage("LLM_DAILY_LIMIT");
        clock.now.set(Instant.parse("2026-11-02T15:00:00Z"));
        budget.reserve();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_daily_usage", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void stopSettingPreventsEvenReservingQuota() {
        assertThatThrownBy(() -> new LlmCallBudget(jdbc, clock, false, 2, settings).reserve())
                .hasMessage("LLM_CALLS_STOPPED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_daily_usage", Integer.class))
                .isZero();
    }

    CurriculumImporter.Entry entry(UUID id, long order, String url) {
        return new CurriculumImporter.Entry(id, "자료구조", "질문", order, List.of(url));
    }

    @Test
    void manifestImportIsRepeatableAndNeverCreatesLetters() {
        var entries = List.of(entry(
                UUID.randomUUID(),
                1000,
                "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Deque.html"));
        assertThat(importer.importEntries(entries)).isEqualTo(1);
        assertThat(importer.importEntries(entries)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM topic_sources", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letters", Integer.class))
                .isZero();
    }

    @Test
    void importDoesNotTreatMixedFixtureSourcesAsMatchingOfficialCurriculum() {
        UUID id = UUID.randomUUID();
        var entries = List.of(entry(id, 1000, "https://docs.oracle.com/a"));
        importer.importEntries(entries);
        jdbc.update(
                "INSERT INTO topic_sources(id,topic_id,url,fixture_key) VALUES(?,?,?,'deque-v1')",
                UUID.randomUUID(),
                id,
                "https://docs.oracle.com/b");
        assertThatThrownBy(() -> importer.importEntries(entries)).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM topic_sources", Integer.class))
                .isEqualTo(2);
    }

    @Test
    void officialCurriculumFilesImportUnchangedAndRepeatAsNoOp() throws Exception {
        var entries = new ArrayList<CurriculumImporter.Entry>();
        for (int part = 1; part <= 5; part++) {
            var path = java.nio.file.Path.of("curriculum/topics_v1.3_part" + part + ".json");
            entries.addAll(Arrays.asList(json.readValue(path.toFile(), CurriculumImporter.Entry[].class)));
            assertThat(importer.importFile(path)).isPositive();
            assertThat(importer.importFile(path)).isZero();
        }
        assertThat(entries)
                .hasSize(402)
                .extracting(CurriculumImporter.Entry::question)
                .doesNotHaveDuplicates();
        assertThat(entries)
                .extracting(CurriculumImporter.Entry::sortOrder)
                .containsExactlyElementsOf(java.util.stream.LongStream.rangeClosed(1, 402)
                        .map(n -> n * 1000)
                        .boxed()
                        .toList());
        assertThat(entries.stream()
                        .map(CurriculumImporter.Entry::category)
                        .distinct()
                        .count())
                .isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM topics", Integer.class))
                .isEqualTo(402);
        for (var entry : entries) {
            var topic = topics.findById(entry.id()).orElseThrow();
            assertThat(topic.getCategory()).isEqualTo(entry.category());
            assertThat(topic.getQuestion()).isEqualTo(entry.question());
            assertThat(topic.getSortOrder()).isEqualTo(entry.sortOrder());
            assertThat(jdbc.queryForList("SELECT url FROM topic_sources WHERE topic_id=?", String.class, entry.id()))
                    .containsExactlyInAnyOrderElementsOf(entry.sources());
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letters", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM generation_attempts", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_deliveries", Integer.class))
                .isZero();
    }

    @Test
    void invalidSourceRollsBackWholeImport() {
        assertThatThrownBy(() -> importer.importEntries(List.of(
                        entry(UUID.randomUUID(), 1000, "https://docs.oracle.com/a"),
                        entry(UUID.randomUUID(), 2000, "http://127.0.0.1/private"))))
                .isInstanceOf(GenerationFailure.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM topics", Integer.class))
                .isZero();
    }

    @Test
    void importRejectsChangesToExistingTopicAndPreservesOrder() {
        UUID id = UUID.randomUUID();
        importer.importEntries(List.of(entry(id, 1000, "https://docs.oracle.com/a")));
        assertThatThrownBy(() -> importer.importEntries(List.of(entry(id, 2000, "https://docs.oracle.com/a"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(topics.findById(id).orElseThrow().getSortOrder()).isEqualTo(1000);
    }

    @Test
    void cleanupRedactsOnlySentPayloadWithoutDestroyingHistory() {
        UUID id = sent();
        clock.now.set(MONDAY.plus(Duration.ofDays(31)));
        maintenance.clean();
        assertThat(jdbc.queryForObject(
                        "SELECT payload::text FROM delivery_dispatches WHERE delivery_id=?", String.class, id))
                .isEqualTo("{}");
        assertThat(jdbc.queryForObject("SELECT status FROM letter_deliveries WHERE id=?", String.class, id))
                .isEqualTo("SENT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_revisions", Integer.class))
                .isEqualTo(1);
    }
}

package dev.csletter.email;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.*;
import com.svix.Webhook;
import dev.csletter.auth.UserPrincipal;
import dev.csletter.curriculum.*;
import dev.csletter.delivery.*;
import dev.csletter.subscription.*;
import dev.csletter.user.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Function;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
        properties = {
            "csletter.email.min-interval-millis=0",
            "csletter.email.link-secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "csletter.email.webhook-secret=whsec_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Import(EmailDeliveryIntegrationTest.Config.class)
class EmailDeliveryIntegrationTest {
    static final String WEBHOOK_SECRET = "whsec_AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    static final Instant MONDAY = Instant.parse("2026-10-11T23:00:00Z");

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17").withDatabaseName("csletter_email_test");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserRepository users;

    @Autowired
    SubscriptionRepository subscriptions;

    @Autowired
    SubscriptionService subscriptionService;

    @Autowired
    TopicRepository topics;

    @Autowired
    CurriculumService curriculum;

    @Autowired
    DeliveryService delivery;

    @Autowired
    LetterDispatchService dispatch;

    @Autowired
    DispatchStore store;

    @Autowired
    ProgressService progress;

    @Autowired
    FakeProvider provider;

    @Autowired
    TestClock clock;

    @Autowired
    ObjectMapper json;

    @Autowired
    MockMvc mvc;

    @Autowired
    UnsubscribeTokens tokens;

    @Autowired
    DevelopmentEmailFixture fixture;

    @Autowired
    org.springframework.transaction.PlatformTransactionManager transactions;

    UUID userId;
    UUID a;

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_suppressions, email_provider_events, delivery_dispatches, email_provider_limits, development_mail_users, auth_tokens, auth_rate_limits, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users");
        clock.now.set(MONDAY);
        provider.reset();
        userId = account("student@example.com", true);
        a = letter(
                "A",
                1000,
                "## 핵심 설명\n원본 설명\n## 꼬리 질문과 답변\n자연스러운 질문과 답변\n```java\nint value = 42;\n```\n| 분류 | 설명 |\n| --- | --- |\n| 배열 | 인덱스 |\n## 추가 학습 자료\n[자료](https://example.com/docs)");
        letter("B", 2000, "B 설명");
    }

    private UUID account(String email, boolean subscribed) {
        var user = users.saveAndFlush(new User(email));
        jdbc.update(
                "UPDATE users SET email_verified_at=? WHERE id=?",
                Timestamp.from(MONDAY.minusSeconds(1)),
                user.getId());
        if (subscribed)
            subscriptions.saveAndFlush(
                    new Subscription(user, EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), MONDAY.minusSeconds(1)));
        return user.getId();
    }

    private UUID letter(String title, long order, String markdown) {
        var topic = topics.saveAndFlush(new Topic("컴퓨터 구조", title + " 질문", order));
        return curriculum.publish(topic.getId(), title, markdown).getId();
    }

    private DispatchStore.DispatchInfo send() {
        return dispatch.sendDue(userId, MONDAY).orElseThrow();
    }

    private List<Map<String, Object>> history() {
        return jdbc.queryForList("SELECT * FROM letter_deliveries ORDER BY id");
    }

    private String message(UUID id) {
        return id.toString();
    }

    private void advance(Duration duration) {
        clock.now.updateAndGet(at -> at.plus(duration));
    }

    private UserPrincipal principal(UUID id) {
        return new UserPrincipal(id, users.findById(id).orElseThrow().getEmail());
    }

    private String payload(UUID id) {
        return jdbc.queryForObject(
                "SELECT payload::text FROM delivery_dispatches WHERE delivery_id=?", String.class, id);
    }

    private String pauseToken(UUID id) throws Exception {
        var header = json.readTree(payload(id))
                .path("headers")
                .path("List-Unsubscribe")
                .asText();
        return header.substring(header.lastIndexOf('/') + 1, header.length() - 1);
    }

    @Test
    void activeUserSelectsFirstThenAdvancesOnlyAtAcceptance() {
        var info = send();
        assertThat(info.status()).isEqualTo("SENT");
        assertThat(info.messageId()).isEqualTo(message(info.deliveryId()));
        assertThat(history().getFirst().get("letter_id")).isEqualTo(a);
        assertThat(progress.nextLetter(userId).orElseThrow().getSortOrder()).isEqualTo(2000);
        assertThat(dispatch.sendDue(userId, MONDAY)).isEmpty();
        assertThat(provider.requests).hasSize(1);
    }

    @Test
    void pausedOrUnsubscribedOrUnverifiedNeverCallsProvider() {
        subscriptionService.pause(userId);
        assertThat(dispatch.sendDue(userId, MONDAY)).isEmpty();
        var noSubscription = account("none@example.com", false);
        assertThat(dispatch.sendDue(noSubscription, MONDAY)).isEmpty();
        subscriptionService.resume(userId, MONDAY.minusSeconds(1));
        jdbc.update("UPDATE users SET email_verified_at=NULL WHERE id=?", userId);
        assertThat(send().status()).isEqualTo("PENDING");
        assertThat(provider.requests).isEmpty();
    }

    @Test
    void htmlAndPlainTextContainFixedRevisionCodeTableAndLinks() throws Exception {
        var info = send();
        var body = json.readTree(payload(info.deliveryId()));
        var document = Jsoup.parse(body.path("html").asText());
        assertThat(document.selectFirst("h1").text()).isEqualTo("A");
        assertThat(document.select("pre code").text()).contains("int value = 42");
        assertThat(document.select("th").eachText()).contains("분류", "설명");
        assertThat(document.text()).contains("원본 설명", "꼬리 질문과 답변", "추가 학습 자료", "구독 설정", "구독 일시정지");
        assertThat(body.path("text").asText().replaceAll("token=[^\\s]+", "token=redacted"))
                .contains("int value = 42", "분류 | 설명", "배열", "https://example.com/docs");
        assertThat(history().getFirst().get("revision_id")).isNotNull();
    }

    @Test
    void failureRetriesSameDeliveryPayloadKeyAndRevision() throws Exception {
        provider.handler = key -> ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "TEMPORARY_API_ERROR");
        var first = send();
        var revision = history().getFirst().get("revision_id");
        var frozen = json.readTree(payload(first.deliveryId()));
        curriculum.revise(a, "바뀐 제목", "바뀐 본문");
        provider.handler = key -> ProviderResult.accepted(key.substring(key.lastIndexOf('/') + 1));
        advance(Duration.ofSeconds(61));
        var retry = dispatch.retry(first.deliveryId());
        assertThat(retry.status()).isEqualTo("SENT");
        assertThat(history()).hasSize(1);
        assertThat(history().getFirst().get("revision_id")).isEqualTo(revision);
        assertThat(json.readTree(payload(first.deliveryId())).path("subject").asText())
                .isEqualTo(frozen.path("subject").asText());
        assertThat(provider.requests).extracting(Request::key).containsOnly("csletter/" + first.deliveryId());
        assertThat(provider.requests.getFirst().payloadHash())
                .isEqualTo(provider.requests.getLast().payloadHash());
        assertThat(history().getFirst().get("attempt_count")).isEqualTo(2);
    }

    @Test
    void temporaryFailureHonorsBackoffBeforeRetry() {
        provider.handler = key -> ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "TEMPORARY_API_ERROR");
        var first = send();
        assertThat(first.failureKind()).isEqualTo("RETRYABLE");
        assertThat(first.retryAt()).isEqualTo(MONDAY.plusSeconds(60));
        dispatch.retry(first.deliveryId());
        assertThat(provider.requests).hasSize(1);
        assertThat(progress.nextLetter(userId).orElseThrow().getId()).isEqualTo(a);
    }

    @Test
    void permanentRejectionNeverRetriesOrSkipsLetter() {
        provider.handler = key -> ProviderResult.failure(ProviderResult.Kind.PERMANENT, "PROVIDER_REJECTED");
        var first = send();
        advance(Duration.ofHours(2));
        assertThat(dispatch.retry(first.deliveryId()).failureKind()).isEqualTo("PERMANENT");
        assertThat(provider.requests).hasSize(1);
        assertThat(progress.nextLetter(userId).orElseThrow().getId()).isEqualTo(a);
    }

    @Test
    void retryStopsAfterFiveAttempts() {
        provider.handler = key -> ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "TEMPORARY_API_ERROR");
        var info = send();
        for (int i = 1; i < 5; i++) {
            clock.now.set(info.retryAt().plusSeconds(1));
            info = dispatch.retry(info.deliveryId());
        }
        assertThat(info.failureKind()).isEqualTo("EXHAUSTED");
        advance(Duration.ofHours(1));
        dispatch.retry(info.deliveryId());
        assertThat(provider.requests).hasSize(5);
        assertThat(history()).hasSize(1);
    }

    @Test
    void rateLimitHonorsRetryAfterAndProviderWideCooldown() {
        provider.handler = key ->
                new ProviderResult(ProviderResult.Kind.RETRYABLE, "RATE_LIMITED", null, Duration.ofMinutes(10), "NONE");
        var first = send();
        assertThat(first.retryAt()).isEqualTo(MONDAY.plusSeconds(600));
        var other = account("other@example.com", true);
        assertThat(dispatch.sendDue(other, MONDAY).orElseThrow().status()).isEqualTo("PENDING");
        dispatch.retry(first.deliveryId());
        assertThat(provider.requests).hasSize(1);
        advance(Duration.ofSeconds(601));
        provider.resetHandler();
        assertThat(dispatch.retry(first.deliveryId()).status()).isEqualTo("SENT");
    }

    @Test
    void concurrentRequestsClaimOneDelivery() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        provider.handler = key -> {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException();
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return ProviderResult.accepted(key.substring(key.lastIndexOf('/') + 1));
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(this::send);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(pool.submit(() -> dispatch.sendDue(userId, MONDAY)).get(3, TimeUnit.SECONDS))
                    .isEmpty();
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).status()).isEqualTo("SENT");
        } finally {
            release.countDown();
        }
        assertThat(history()).hasSize(1);
        assertThat(provider.requests).hasSize(1);
    }

    @Test
    void noDatabaseLockIsHeldDuringHttpAndInFlightResultSurvivesPause() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        provider.handler = key -> {
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            return ProviderResult.accepted(key.substring(key.lastIndexOf('/') + 1));
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(this::send);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            pool.submit(() -> subscriptionService.pause(userId)).get(3, TimeUnit.SECONDS);
            release.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS).status()).isEqualTo("SENT");
        } finally {
            release.countDown();
        }
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.PAUSED);
    }

    @Test
    void unknownTimeoutReusesFrozenRequestWithinWindow() {
        provider.handler = key -> ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "TIMEOUT");
        var first = send();
        assertThat(first.failureKind()).isEqualTo("UNKNOWN");
        advance(Duration.ofSeconds(61));
        provider.resetHandler();
        assertThat(dispatch.retry(first.deliveryId()).status()).isEqualTo("SENT");
        assertThat(provider.requests.getFirst().payloadHash())
                .isEqualTo(provider.requests.getLast().payloadHash());
    }

    @Test
    void idempotencyWindowExpiryBlocksEvenKnownRetryableFailure() {
        provider.handler = key -> ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "TIMEOUT");
        var first = send();
        advance(Duration.ofHours(23));
        assertThat(dispatch.retry(first.deliveryId()).failureKind()).isEqualTo("REVIEW");
        assertThat(provider.requests).hasSize(1);
        assertThat(progress.nextLetter(userId).orElseThrow().getId()).isEqualTo(a);
    }

    @Test
    void staleProcessingCanRecoverWithSameKeyBeforeDeadline() {
        var plan = delivery.prepareDueDelivery(userId, MONDAY).orElseThrow();
        var original = store.claim(plan.deliveryId(), true).orElseThrow();
        assertThat(dispatch.retry(plan.deliveryId()).status()).isEqualTo("PROCESSING");
        advance(Duration.ofMinutes(5).plusSeconds(1));
        assertThat(dispatch.retry(plan.deliveryId()).status()).isEqualTo("SENT");
        assertThat(provider.requests.getFirst().key()).isEqualTo(original.key());
        assertThat(history().getFirst().get("attempt_count")).isEqualTo(2);
    }

    @Test
    void staleProcessingAfterDeadlineRequiresReview() {
        var plan = delivery.prepareDueDelivery(userId, MONDAY).orElseThrow();
        store.claim(plan.deliveryId(), true).orElseThrow();
        advance(Duration.ofHours(24));
        assertThat(dispatch.retry(plan.deliveryId()).failureKind()).isEqualTo("REVIEW");
        assertThat(provider.requests).isEmpty();
    }

    @Test
    void smtpTimeoutOrCrashNeverAutomaticallyResends() {
        provider.idempotent = false;
        provider.providerName = "mailpit";
        provider.handler = key -> ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "SMTP_RESULT_UNKNOWN");
        var first = send();
        assertThat(first.failureKind()).isEqualTo("REVIEW");
        advance(Duration.ofMinutes(6));
        dispatch.retry(first.deliveryId());
        assertThat(provider.requests).hasSize(1);
    }

    @Test
    void providerSwitchDoesNotSendChangedRequest() {
        provider.handler = key -> ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "TEMPORARY_API_ERROR");
        var first = send();
        provider.providerName = "mailpit";
        advance(Duration.ofMinutes(2));
        assertThat(dispatch.retry(first.deliveryId()).failureKind()).isEqualTo("REVIEW");
        assertThat(provider.requests).hasSize(1);
    }

    private String event(String type, String messageId, boolean hard, UUID correlation) throws Exception {
        return json.writeValueAsString(Map.of(
                "type",
                type,
                "created_at",
                clock.instant().toString(),
                "data",
                Map.of(
                        "email_id",
                        messageId,
                        "bounce",
                        Map.of("type", hard ? "Permanent" : "Transient"),
                        "tags",
                        correlation == null ? Map.of() : Map.of("csletter_delivery", correlation.toString()))));
    }

    private ResultActions webhook(String id, String payload) throws Exception {
        long timestamp = Instant.now().getEpochSecond();
        return mvc.perform(post("/api/email/webhooks/resend")
                .contentType("application/json")
                .content(payload)
                .header("svix-id", id)
                .header("svix-timestamp", timestamp)
                .header("svix-signature", new Webhook(WEBHOOK_SECRET).sign(id, timestamp, payload)));
    }

    @Test
    void signedDeliveredEventUpdatesSeparateOutcome() throws Exception {
        var first = send();
        var before = history();
        webhook("event-delivered", event("email.delivered", first.messageId(), false, null))
                .andExpect(status().isNoContent());
        assertThat(store.info(first.deliveryId()).outcome()).isEqualTo("DELIVERED");
        assertThat(history()).isEqualTo(before);
    }

    @Test
    void duplicateEventIsStoredAndAppliedOnce() throws Exception {
        var first = send();
        String payload = event("email.bounced", first.messageId(), true, null);
        webhook("duplicate", payload).andExpect(status().isNoContent());
        subscriptionService.resume(userId, MONDAY.plusSeconds(1));
        webhook("duplicate", payload).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_provider_events", Integer.class))
                .isEqualTo(1);
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(dispatch.sendDue(userId, MONDAY.plus(Duration.ofDays(1)))
                        .orElseThrow()
                        .status())
                .isEqualTo("PENDING");
        assertThat(provider.requests).hasSize(1);
    }

    @Test
    void complaintAndBounceAreNotOverwrittenByOutOfOrderSuccess() throws Exception {
        var first = send();
        webhook("complaint", event("email.complained", first.messageId(), false, null))
                .andExpect(status().isNoContent());
        advance(Duration.ofSeconds(10));
        webhook("delivered-later", event("email.delivered", first.messageId(), false, null))
                .andExpect(status().isNoContent());
        webhook("bounce-later", event("email.bounced", first.messageId(), true, null))
                .andExpect(status().isNoContent());
        assertThat(store.info(first.deliveryId()).outcome()).isEqualTo("COMPLAINED");
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.PAUSED);
        assertThat(jdbc.queryForObject("SELECT reason FROM email_suppressions WHERE user_id=?", String.class, userId))
                .isEqualTo("COMPLAINED");
        assertThat(history().getFirst().get("status")).isEqualTo("SENT");
    }

    @Test
    void hardBouncePausesAndPreservesUserSubscriptionDaysAndProgress() throws Exception {
        var first = send();
        var before = history();
        var days = subscriptionService.get(userId).weekdays();
        webhook("hard-bounce", event("email.bounced", first.messageId(), true, null))
                .andExpect(status().isNoContent());
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.PAUSED);
        assertThat(subscriptionService.get(userId).weekdays()).isEqualTo(days);
        assertThat(history()).isEqualTo(before);
        assertThat(users.findById(userId)).isPresent();
    }

    @Test
    void softBounceDoesNotPauseSubscription() throws Exception {
        var first = send();
        webhook("soft-bounce", event("email.bounced", first.messageId(), false, null))
                .andExpect(status().isNoContent());
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_suppressions", Integer.class))
                .isZero();
        assertThat(store.info(first.deliveryId()).outcome()).isEqualTo("DELAYED");
        advance(Duration.ofSeconds(1));
        webhook("delivered-after-soft-bounce", event("email.delivered", first.messageId(), false, null))
                .andExpect(status().isNoContent());
        assertThat(store.info(first.deliveryId()).outcome()).isEqualTo("DELIVERED");
    }

    @Test
    void webhookBeforeApiResponseIsDurablyMatchedEvenWithoutTags() {
        provider.handler = key -> {
            store.event(
                    "early", key.substring(key.lastIndexOf('/') + 1), "email.delivered", clock.instant(), false, null);
            return ProviderResult.accepted(key.substring(key.lastIndexOf('/') + 1));
        };
        var first = send();
        assertThat(first.status()).isEqualTo("SENT");
        assertThat(first.outcome()).isEqualTo("DELIVERED");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM email_provider_events WHERE processed_at IS NOT NULL", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void uncorrelatedWebhookOverlappingAcceptanceCommitIsReplayed() throws Exception {
        UUID id = delivery.prepareDueDelivery(userId, MONDAY).orElseThrow().deliveryId();
        var attempt = store.claim(id, true).orElseThrow();
        var recorded = new CountDownLatch(1);
        var eventSaved = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var result = pool.submit(() -> {
                var info = new org.springframework.transaction.support.TransactionTemplate(transactions)
                        .execute(transaction -> {
                            var accepted = store.record(attempt, ProviderResult.accepted(id.toString()));
                            recorded.countDown();
                            try {
                                if (!eventSaved.await(10, TimeUnit.SECONDS))
                                    throw new IllegalStateException("Event not saved");
                            } catch (InterruptedException failure) {
                                Thread.currentThread().interrupt();
                                throw new IllegalStateException("Interrupted");
                            }
                            return accepted;
                        });
                return store.replayPending(info);
            });
            try {
                assertThat(recorded.await(10, TimeUnit.SECONDS)).isTrue();
                store.event("commit-race", id.toString(), "email.delivered", MONDAY, false, null);
                assertThat(jdbc.queryForObject(
                                "SELECT count(*) FROM email_provider_events WHERE processed_at IS NOT NULL",
                                Integer.class))
                        .isZero();
            } finally {
                eventSaved.countDown();
            }
            assertThat(result.get(10, TimeUnit.SECONDS).outcome()).isEqualTo("DELIVERED");
            assertThat(store.info(id).status()).isEqualTo("SENT");
            assertThat(jdbc.queryForObject("SELECT attempt_count FROM letter_deliveries WHERE id=?", Integer.class, id))
                    .isEqualTo(1);
        }
    }

    @Test
    void correlatedWebhookCanResolveTimeoutBeforeHttpFailureReturns() {
        provider.handler = key -> {
            var id = UUID.fromString(key.substring(key.lastIndexOf('/') + 1));
            store.event("correlated", id.toString(), "email.delivered", clock.instant(), false, id);
            return ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "TIMEOUT");
        };
        var first = send();
        assertThat(first.status()).isEqualTo("SENT");
        assertThat(first.outcome()).isEqualTo("DELIVERED");
        assertThat(first.failureKind()).isNull();
    }

    @Test
    void badSignatureAndTamperedOrExpiredRequestsAreRejected() throws Exception {
        var first = send();
        var payload = event("email.delivered", first.messageId(), false, null);
        mvc.perform(post("/api/email/webhooks/resend")
                        .contentType("application/json")
                        .content(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_WEBHOOK_SIGNATURE"));
        long now = Instant.now().getEpochSecond();
        mvc.perform(post("/api/email/webhooks/resend")
                        .contentType("application/json")
                        .content(payload + " ")
                        .header("svix-id", "tampered")
                        .header("svix-timestamp", now)
                        .header("svix-signature", new Webhook(WEBHOOK_SECRET).sign("tampered", now, payload)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/email/webhooks/resend")
                        .contentType("application/json")
                        .content(payload)
                        .header("svix-id", "expired")
                        .header("svix-timestamp", now - 600)
                        .header("svix-signature", new Webhook(WEBHOOK_SECRET).sign("expired", now - 600, payload)))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM email_provider_events", Integer.class))
                .isZero();
    }

    @Test
    void unknownMessageIsStoredWithoutAffectingUnrelatedUser() throws Exception {
        webhook("unmatched", event("email.complained", "unknown-message", false, null))
                .andExpect(status().isNoContent());
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM email_provider_events WHERE delivery_id IS NULL", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void getPreviewNeverUnsubscribesAndConfirmationIsIdempotent() throws Exception {
        var first = send();
        String token = pauseToken(first.deliveryId());
        var before = history();
        mvc.perform(get("/email/unsubscribe.html")).andExpect(status().isOk());
        mvc.perform(get("/api/email/unsubscribe/one-click/" + token)).andExpect(status().isNoContent());
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        for (int i = 0; i < 2; i++)
            mvc.perform(post("/api/email/unsubscribe")
                            .with(csrf())
                            .contentType("application/json")
                            .content(json.writeValueAsString(Map.of("token", token))))
                    .andExpect(status().isNoContent());
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.PAUSED);
        assertThat(history()).isEqualTo(before);
    }

    @Test
    void humanUnsubscribeRequiresCsrfAndValidUnexpiredToken() throws Exception {
        var first = send();
        String token = pauseToken(first.deliveryId());
        mvc.perform(post("/api/email/unsubscribe")
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("token", token))))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/email/unsubscribe")
                        .with(csrf())
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("token", "invalid"))))
                .andExpect(status().isBadRequest());
        advance(Duration.ofDays(91));
        mvc.perform(post("/api/email/unsubscribe")
                        .with(csrf())
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("token", token))))
                .andExpect(status().isBadRequest());
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    @Test
    void oneClickRequiresSignedTokenAndExactBodyWithoutSessionCsrf() throws Exception {
        var first = send();
        String token = pauseToken(first.deliveryId());
        mvc.perform(post("/api/email/unsubscribe/one-click/" + token)
                        .contentType("application/x-www-form-urlencoded")
                        .param("List-Unsubscribe", "Wrong"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/email/unsubscribe/one-click/invalid")
                        .contentType("application/x-www-form-urlencoded")
                        .param("List-Unsubscribe", "One-Click"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/email/unsubscribe/one-click/" + token)
                        .contentType("application/x-www-form-urlencoded")
                        .param("List-Unsubscribe", "One-Click"))
                .andExpect(status().isNoContent());
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.PAUSED);
    }

    @Test
    void alteredDeliveryIdCannotPauseAnotherAccount() throws Exception {
        var first = send();
        String token = pauseToken(first.deliveryId());
        var other = account("other@example.com", true);
        var otherInfo = dispatch.sendDue(other, MONDAY).orElseThrow();
        String tampered = token.replace(
                first.deliveryId().toString(), otherInfo.deliveryId().toString());
        mvc.perform(post("/api/email/unsubscribe")
                        .with(csrf())
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("token", tampered))))
                .andExpect(status().isBadRequest());
        assertThat(subscriptionService.get(other).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(subscriptionService.get(userId).status()).isEqualTo(SubscriptionStatus.ACTIVE);
    }

    @Test
    void reconciliationUsesKnownIdWithoutResending() {
        var first = send();
        provider.lookup = new ProviderResult(
                ProviderResult.Kind.ACCEPTED, "ACCEPTED", first.messageId(), Duration.ZERO, "DELIVERED");
        assertThat(dispatch.reconcile(first.deliveryId()).outcome()).isEqualTo("DELIVERED");
        assertThat(provider.requests).hasSize(1);
    }

    @Test
    void overlappingLoginMailsWaitForTheirTurnInsteadOfFailing() throws Exception {
        var limits = new MailProviderLimits(jdbc, new EmailProperties("resend", "", "", "", "", 200));
        var clock = Clock.systemUTC();
        long started = System.nanoTime();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var results = pool.invokeAll(Collections.<java.util.concurrent.Callable<Boolean>>nCopies(
                    4, () -> limits.awaitReserved("login-test", clock.instant())));
            for (var result : results) assertThat(result.get()).isTrue();
        }
        assertThat(Duration.ofNanos(System.nanoTime() - started))
                .isBetween(Duration.ofMillis(590), Duration.ofSeconds(5));
        // Provider의 429 대기처럼 길면 붙잡아 두지 않고 바로 실패합니다.
        jdbc.update(
                "UPDATE email_provider_limits SET next_allowed_at=? WHERE provider='login-test'",
                Timestamp.from(clock.instant().plusSeconds(60)));
        assertThat(limits.awaitReserved("login-test", clock.instant())).isFalse();
    }

    @Test
    void lookupWaitsForProviderWideCooldown() {
        var first = send();
        provider.lookup = new ProviderResult(
                ProviderResult.Kind.ACCEPTED, "ACCEPTED", first.messageId(), Duration.ZERO, "DELIVERED");
        jdbc.update(
                "UPDATE email_provider_limits SET next_allowed_at=? WHERE provider='resend'",
                Timestamp.from(MONDAY.plusSeconds(60)));
        assertThat(dispatch.reconcile(first.deliveryId()).outcome()).isEqualTo("NONE");
        advance(Duration.ofSeconds(61));
        assertThat(dispatch.reconcile(first.deliveryId()).outcome()).isEqualTo("DELIVERED");
        assertThat(provider.requests).hasSize(1);
    }

    @Test
    void lookupRateLimitAlsoDelaysOtherUsersSendingWithoutChangingSentHistory() {
        var first = send();
        provider.lookup = new ProviderResult(
                ProviderResult.Kind.RETRYABLE, "RATE_LIMITED", null, Duration.ofSeconds(1200), "NONE");
        assertThat(dispatch.reconcile(first.deliveryId()).status()).isEqualTo("SENT");
        UUID other = account("lookup-wait@example.com", true);
        assertThat(dispatch.sendDue(other, MONDAY).orElseThrow().status()).isEqualTo("PENDING");
        assertThat(provider.requests).hasSize(1);
        advance(Duration.ofSeconds(1201));
        assertThat(dispatch.sendDue(other, MONDAY).orElseThrow().status()).isEqualTo("SENT");
        assertThat(provider.requests).hasSize(2);
        assertThat(store.info(first.deliveryId()).failureKind()).isNull();
    }

    @Test
    void localFixtureRestrictsIdentityAndPreservesExistingData() throws Exception {
        provider.providerName = "mailpit";
        mvc.perform(post("/api/dev/email/fixture").with(user(principal(userId))).with(csrf()))
                .andExpect(status().isForbidden());
        var demo = account(DevelopmentEmailFixture.EMAIL, false);
        var demoPrincipal = principal(demo);
        mvc.perform(post("/api/dev/email/send-next").with(user(demoPrincipal)).with(csrf()))
                .andExpect(status().isForbidden());
        for (int i = 0; i < 2; i++)
            mvc.perform(post("/api/dev/email/fixture").with(user(demoPrincipal)).with(csrf()))
                    .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM development_mail_users", Integer.class))
                .isEqualTo(1);
        assertThat(topics.count()).isEqualTo(2);
        clock.now.set(MONDAY.plusSeconds(10)); // 08:00:10이며 실제 슬롯이 아닙니다.
        mvc.perform(post("/api/dev/email/send-next").with(user(demoPrincipal)).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_deliveries WHERE user_id=?", Integer.class, userId))
                .isZero();
        var otherDelivery = jdbc.queryForObject("SELECT id FROM letter_deliveries WHERE user_id=?", UUID.class, demo);
        mvc.perform(post("/api/dev/email/deliveries/" + otherDelivery + "/retry")
                        .with(user(principal(userId)))
                        .with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    void developmentApisRequireAuthenticationAndCsrf() throws Exception {
        mvc.perform(post("/api/dev/email/fixture").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/dev/email/send-next").with(user(principal(userId))))
                .andExpect(status().isForbidden());
    }

    @Test
    void oversizedContentIsPermanentRenderFailureWithoutProviderCall() {
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_provider_events, delivery_dispatches, letter_deliveries, letter_revisions, letters, topics");
        letter("큰 본문", 1000, "x".repeat(200001));
        var first = send();
        assertThat(first.status()).isEqualTo("FAILED");
        assertThat(first.failureKind()).isEqualTo("PERMANENT");
        dispatch.retry(first.deliveryId());
        assertThat(provider.requests).isEmpty();
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        FakeProvider fakeProvider() {
            return new FakeProvider();
        }

        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock();
        }
    }

    static class TestClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(MONDAY);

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

    record Request(String key, String payloadHash) {}

    static class FakeProvider implements LetterMailProvider {
        final List<Request> requests = new CopyOnWriteArrayList<>();
        volatile String providerName = "resend";
        volatile boolean idempotent = true;
        volatile Function<String, ProviderResult> handler;
        volatile ProviderResult lookup;

        FakeProvider() {
            reset();
        }

        void reset() {
            requests.clear();
            providerName = "resend";
            idempotent = true;
            lookup = ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "NO_LOOKUP");
            resetHandler();
        }

        void resetHandler() {
            handler = key -> ProviderResult.accepted(key.substring(key.lastIndexOf('/') + 1));
        }

        public String name() {
            return providerName;
        }

        public boolean supportsIdempotency() {
            return idempotent;
        }

        public ProviderResult send(String payload, String key) {
            try {
                requests.add(new Request(
                        key,
                        HexFormat.of()
                                .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                                        .digest(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            return handler.apply(key);
        }

        public ProviderResult lookup(String id) {
            return lookup;
        }
    }
}

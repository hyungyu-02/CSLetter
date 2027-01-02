package dev.csletter;

import static org.assertj.core.api.Assertions.*;

import dev.csletter.curriculum.*;
import dev.csletter.delivery.*;
import dev.csletter.subscription.*;
import dev.csletter.user.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Testcontainers
class DomainIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17").withDatabaseName("csletter_test");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    UserRepository users;

    @Autowired
    SubscriptionRepository subscriptions;

    @Autowired
    SubscriptionService subscriptionService;

    @Autowired
    TopicRepository topics;

    @Autowired
    LetterRepository letters;

    @Autowired
    LetterRevisionRepository revisions;

    @Autowired
    LetterDeliveryRepository deliveries;

    @Autowired
    CurriculumService curriculum;

    @Autowired
    ProgressService progress;

    @Autowired
    DeliveryService delivery;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TestRestTemplate http;

    private static final Instant MONDAY = Instant.parse("2026-10-11T23:00:00Z");
    private UUID userId;

    @BeforeEach
    void resetDatabase() {
        // Testcontainers가 생성한 전용 DB에서만 실행합니다. Flyway 이력은 유지합니다.
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_suppressions, email_provider_events, delivery_dispatches, email_provider_limits, development_mail_users, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users");
        userId = createUser("student@example.com");
    }

    private UUID createUser(String email) {
        User user = users.saveAndFlush(new User(email));
        subscriptions.saveAndFlush(
                new Subscription(user, EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), MONDAY.minusSeconds(1)));
        return user.getId();
    }

    private Letter letter(String label, long order) {
        Topic topic = topics.saveAndFlush(new Topic("컴퓨터 구조·자료구조", label + " 질문", order));
        return curriculum.publish(topic.getId(), label, "## 답변\n" + label + " 설명");
    }

    private DeliveryPlan prepare(Instant slot) {
        return delivery.prepareDueDelivery(userId, slot).orElseThrow();
    }

    private DeliveryPlan send(Instant slot) {
        var plan = prepare(slot);
        delivery.start(plan.deliveryId());
        delivery.markSent(plan.deliveryId(), slot.plusSeconds(1));
        return plan;
    }

    private void assertNext(Letter letter) {
        assertThat(progress.nextLetter(userId).orElseThrow().getId()).isEqualTo(letter.getId());
    }

    @Test
    void newUserStartsAtFirstLetter() {
        Letter a = letter("A", 1000);
        letter("B", 2000);
        assertNext(a);
        assertThat(progress.activeLetters()).extracting(Letter::getSortOrder).containsExactly(1000L, 2000L);
    }

    @Test
    void sentAAndBSelectC() {
        letter("A", 1000);
        letter("B", 2000);
        Letter c = letter("C", 3000);
        send(MONDAY);
        send(MONDAY.plus(Duration.ofDays(1)));
        assertNext(c);
        assertThat(progress.sentLetters(userId)).hasSize(2);
    }

    @Test
    void insertedLetterIsSelectedEvenBehindPreviouslySentPosition() {
        letter("A", 1000);
        letter("B", 2000);
        Letter c = letter("C", 3000);
        send(MONDAY);
        send(MONDAY.plus(Duration.ofDays(1)));
        Letter x = letter("X", 1500);
        assertNext(x);
        assertThat(send(MONDAY.plus(Duration.ofDays(2))).letterId()).isEqualTo(x.getId());
        assertNext(c);
    }

    @Test
    void archivedLetterIsExcluded() {
        Letter a = letter("A", 1000);
        Letter b = letter("B", 2000);
        curriculum.archiveTopic(a.getTopic().getId());
        assertNext(b);
        assertThat(progress.activeLetters()).extracting(Letter::getId).containsExactly(b.getId());
    }

    @Test
    void pausedSubscriptionIsExcludedAndResumePreservesProgress() {
        letter("A", 1000);
        Letter b = letter("B", 2000);
        send(MONDAY);
        subscriptionService.pause(userId);
        assertThat(delivery.prepareDueDelivery(userId, MONDAY.plus(Duration.ofDays(1))))
                .isEmpty();
        subscriptionService.resume(userId, MONDAY.plusSeconds(2));
        assertThat(prepare(MONDAY.plus(Duration.ofDays(1))).letterId()).isEqualTo(b.getId());
        assertThat(progress.sentLetters(userId)).hasSize(1);
    }

    @Test
    void failedDeliveryIsRetriedBeforeNewlyInsertedLetter() {
        Letter a = letter("A", 1000);
        letter("B", 2000);
        var first = prepare(MONDAY);
        delivery.start(first.deliveryId());
        delivery.markFailed(first.deliveryId(), "SIMULATED_FAILURE");
        letter("X", 500);
        assertNext(a);
        var retry = prepare(MONDAY.plus(Duration.ofDays(1)));
        assertThat(retry.deliveryId()).isEqualTo(first.deliveryId());
        delivery.start(retry.deliveryId());
        delivery.markSent(retry.deliveryId(), MONDAY.plus(Duration.ofDays(1)).plusSeconds(1));
        assertThat(jdbc.queryForObject(
                        "select attempt_count from letter_deliveries where id = ?", Integer.class, first.deliveryId()))
                .isEqualTo(2);
        assertThat(delivery.prepareDueDelivery(userId, MONDAY.plus(Duration.ofDays(1))))
                .isEmpty();
    }

    @Test
    void preparingTwiceReusesOneDelivery() {
        letter("A", 1000);
        var first = prepare(MONDAY);
        assertThat(prepare(MONDAY).deliveryId()).isEqualTo(first.deliveryId());
        assertThat(deliveries.count()).isEqualTo(1);
    }

    @Test
    void duplicateUserLetterIsRejectedByDatabase() {
        letter("A", 1000);
        var first = prepare(MONDAY);
        assertConstraint(
                "uk_delivery_user_letter",
                () -> jdbc.update(
                        """
                insert into letter_deliveries (id,user_id,letter_id,revision_id,scheduled_at,status,attempt_count,created_at)
                select ?,user_id,letter_id,revision_id,scheduled_at + interval '1 day','PENDING',0,now()
                from letter_deliveries where id = ?
                """,
                        UUID.randomUUID(),
                        first.deliveryId()));
    }

    @Test
    void reorderedLetterRetainsIdAndDeliveryRelationship() {
        Letter a = letter("A", 1000);
        Letter b = letter("B", 2000);
        Letter c = letter("C", 3000);
        var sent = send(MONDAY);
        curriculum.moveTopic(c.getTopic().getId(), 500);
        assertNext(c);
        assertThat(jdbc.queryForObject(
                        "select letter_id from letter_deliveries where id = ?", UUID.class, sent.deliveryId()))
                .isEqualTo(a.getId());
        assertThat(progress.activeLetters()).extracting(Letter::getId).containsExactly(c.getId(), a.getId(), b.getId());
        assertThat(jdbc.queryForObject(
                        "select sort_order from topics where id = ?",
                        Long.class,
                        c.getTopic().getId()))
                .isEqualTo(500L);
    }

    @Test
    void revisionChangePreservesSentHistoryAndNewUserGetsLatest() {
        Letter a = letter("A", 1000);
        var sent = send(MONDAY);
        var latest = curriculum.revise(a.getId(), "A 수정", "## 최신 설명");
        assertThat(jdbc.queryForObject(
                        "select revision_id from letter_deliveries where id = ?", UUID.class, sent.deliveryId()))
                .isEqualTo(sent.revisionId());
        assertThat(progress.nextLetter(userId)).isEmpty();
        var otherUser = createUser("other@example.com");
        var next = delivery.prepareDueDelivery(otherUser, MONDAY).orElseThrow();
        assertThat(next.revisionId()).isEqualTo(latest.getId());
        assertThat(next.revision()).isEqualTo(2);
    }

    @Test
    void retryUsesOriginallyReservedRevision() {
        Letter a = letter("A", 1000);
        var first = prepare(MONDAY);
        delivery.start(first.deliveryId());
        delivery.markFailed(first.deliveryId(), "SIMULATED_FAILURE");
        curriculum.revise(a.getId(), "수정", "새 콘텐츠");
        assertThat(prepare(MONDAY.plus(Duration.ofDays(1))).revisionId()).isEqualTo(first.revisionId());
    }

    @Test
    void sentSlotCannotAdvanceToAnotherLetterOnRerun() {
        letter("A", 1000);
        letter("B", 2000);
        send(MONDAY);
        assertThat(delivery.prepareDueDelivery(userId, MONDAY)).isEmpty();
        assertThat(deliveries.count()).isEqualTo(1);
    }

    @Test
    void pendingTopicBlocksLaterContentUntilRecovered() {
        Topic pending = topics.saveAndFlush(new Topic("운영체제·동시성", "앞선 질문", 1000));
        letter("B", 2000);
        assertThat(progress.nextLetter(userId)).isEmpty();
        assertThat(delivery.prepareDueDelivery(userId, MONDAY)).isEmpty();
        Letter recovered = curriculum.publish(pending.getId(), "A", "설명");
        assertNext(recovered);
    }

    @Test
    void deferredTopicBlocksDeliveryButLaterTopicCanBePublished() {
        Topic pending = new Topic("운영체제·동시성", "보류 질문", 1000);
        pending.defer();
        topics.saveAndFlush(pending);
        Letter b = letter("B", 2000);
        assertThat(progress.nextLetter(userId)).isEmpty();
        curriculum.archiveTopic(pending.getId());
        assertNext(b);
    }

    @Test
    void archivedFailureBlocksAutomaticAdvance() {
        Letter a = letter("A", 1000);
        letter("B", 2000);
        var first = prepare(MONDAY);
        delivery.start(first.deliveryId());
        delivery.markFailed(first.deliveryId(), "SIMULATED_FAILURE");
        curriculum.archiveTopic(a.getTopic().getId());
        assertThat(progress.nextLetter(userId)).isEmpty();
        assertThat(delivery.prepareDueDelivery(userId, MONDAY.plus(Duration.ofDays(1))))
                .isEmpty();
    }

    @Test
    void processingDeliveryCannotBePreparedOrClaimedAgain() {
        letter("A", 1000);
        var plan = prepare(MONDAY);
        delivery.start(plan.deliveryId());
        assertThat(delivery.prepareDueDelivery(userId, MONDAY)).isEmpty();
        assertThatIllegalStateException().isThrownBy(() -> delivery.start(plan.deliveryId()));
        assertThat(progress.nextLetter(userId).orElseThrow().getId()).isEqualTo(plan.letterId());
    }

    @Test
    void invalidStateTransitionsAreRejected() {
        letter("A", 1000);
        var plan = prepare(MONDAY);
        assertThatIllegalStateException().isThrownBy(() -> delivery.markSent(plan.deliveryId(), MONDAY.plusSeconds(1)));
        delivery.start(plan.deliveryId());
        assertThatIllegalArgumentException()
                .isThrownBy(() -> delivery.markSent(plan.deliveryId(), MONDAY.minusSeconds(1)));
        delivery.markSent(plan.deliveryId(), MONDAY.plusSeconds(1));
        assertThatIllegalStateException().isThrownBy(() -> delivery.markFailed(plan.deliveryId(), "FAILURE"));
    }

    @Test
    void changedWeekdaysInvalidatePreparedButUnstartedJob() {
        letter("A", 1000);
        var plan = prepare(MONDAY);
        subscriptionService.changeWeekdays(userId, Set.of(DayOfWeek.TUESDAY), MONDAY.plusSeconds(1));
        assertThatIllegalStateException().isThrownBy(() -> delivery.start(plan.deliveryId()));
        assertThat(prepare(MONDAY.plus(Duration.ofDays(1))).deliveryId()).isEqualTo(plan.deliveryId());
        delivery.start(plan.deliveryId());
    }

    @Test
    void overlappingWeekdayChangesDoNotViolateUniqueConstraint() {
        subscriptionService.changeWeekdays(userId, Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY), MONDAY);
        subscriptionService.changeWeekdays(
                userId, Set.of(DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY), MONDAY.plusSeconds(1));
        assertThat(jdbc.queryForList("select weekday from subscription_schedules", String.class))
                .containsExactlyInAnyOrder("TUESDAY", "WEDNESDAY");
    }

    @Test
    void twoConcurrentPreparationsCreateOneRecord() throws Exception {
        letter("A", 1000);
        var results = concurrently(() -> prepare(MONDAY).deliveryId());
        assertThat(results.get(0)).isEqualTo(results.get(1));
        assertThat(deliveries.count()).isEqualTo(1);
    }

    @Test
    void onlyOneConcurrentWorkerCanStart() throws Exception {
        letter("A", 1000);
        var plan = prepare(MONDAY);
        var results = concurrently(() -> {
            try {
                delivery.start(plan.deliveryId());
                return true;
            } catch (IllegalStateException expected) {
                return false;
            }
        });
        assertThat(results).containsExactlyInAnyOrder(true, false);
    }

    private <T> List<T> concurrently(Callable<T> task) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<T> gated = () -> {
                ready.countDown();
                start.await(10, TimeUnit.SECONDS);
                return task.call();
            };
            var first = pool.submit(gated);
            var second = pool.submit(gated);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        }
    }

    @Test
    void userEmailUniqueConstraintIsEnforced() {
        assertConstraint("uk_users_email", () -> users.saveAndFlush(new User("STUDENT@example.com")));
    }

    @Test
    void oneSubscriptionPerUserIsEnforced() {
        assertConstraint(
                "uk_subscription_user",
                () -> jdbc.update(
                        """
                insert into subscriptions (id,user_id,status,schedule_changed_at,created_at)
                select ?,user_id,status,schedule_changed_at,now() from subscriptions where user_id = ?
                """,
                        UUID.randomUUID(),
                        userId));
    }

    @Test
    void duplicateScheduleIsRejected() {
        assertConstraint(
                "uk_schedule_weekday",
                () -> jdbc.update(
                        """
                insert into subscription_schedules (id,subscription_id,weekday,created_at)
                select ?,subscription_id,weekday,now() from subscription_schedules limit 1
                """,
                        UUID.randomUUID()));
    }

    @Test
    void oneLetterPerTopicIsEnforced() {
        Letter a = letter("A", 1000);
        assertConstraint(
                "uk_letter_topic",
                () -> jdbc.update(
                        """
                insert into letters (id,topic_id,sort_order,status,created_at)
                select ?,topic_id,9000,status,now() from letters where id = ?
                """,
                        UUID.randomUUID(),
                        a.getId()));
    }

    @Test
    void revisionNumberIsUniquePerLetter() {
        Letter a = letter("A", 1000);
        assertConstraint(
                "uk_letter_revision",
                () -> jdbc.update(
                        """
                insert into letter_revisions (id,letter_id,revision,title,content_markdown,created_at)
                select ?,letter_id,revision,title,content_markdown,now() from letter_revisions where letter_id = ?
                """,
                        UUID.randomUUID(),
                        a.getId()));
    }

    @Test
    void deliveryRevisionMustBelongToItsLetter() {
        Letter a = letter("A", 1000);
        Letter b = letter("B", 2000);
        UUID otherRevision = revisions
                .findFirstByLetterIdOrderByRevisionDesc(b.getId())
                .orElseThrow()
                .getId();
        assertConstraint(
                "fk_delivery_revision_letter",
                () -> jdbc.update(
                        """
                insert into letter_deliveries (id,user_id,letter_id,revision_id,scheduled_at,status,attempt_count,created_at)
                values (?,?,?,?,?,'PENDING',0,now())
                """,
                        UUID.randomUUID(),
                        userId,
                        a.getId(),
                        otherRevision,
                        java.sql.Timestamp.from(MONDAY)));
    }

    @Test
    void duplicateDeliverySlotIsRejectedByDatabase() {
        letter("A", 1000);
        Letter b = letter("B", 2000);
        prepare(MONDAY);
        UUID revision = revisions
                .findFirstByLetterIdOrderByRevisionDesc(b.getId())
                .orElseThrow()
                .getId();
        assertConstraint(
                "uk_delivery_user_slot",
                () -> jdbc.update(
                        """
                insert into letter_deliveries (id,user_id,letter_id,revision_id,scheduled_at,status,attempt_count,created_at)
                values (?,?,?,?,?,'PENDING',0,now())
                """,
                        UUID.randomUUID(),
                        userId,
                        b.getId(),
                        revision,
                        java.sql.Timestamp.from(MONDAY)));
    }

    @Test
    void unavailableEmptyCurriculumDoesNotCreateDelivery() {
        assertThat(progress.nextLetter(userId)).isEmpty();
        assertThat(delivery.prepareDueDelivery(userId, MONDAY)).isEmpty();
        assertThat(deliveries.count()).isZero();
    }

    @Test
    void draftLetterBlocksLaterContent() {
        Letter a = letter("A", 1000);
        letter("B", 2000);
        jdbc.update("update letters set status = 'DRAFT' where id = ?", a.getId());
        assertThat(progress.nextLetter(userId)).isEmpty();
        assertThat(delivery.prepareDueDelivery(userId, MONDAY)).isEmpty();
    }

    @Test
    void usersHaveIndependentProgress() {
        Letter a = letter("A", 1000);
        Letter b = letter("B", 2000);
        send(MONDAY);
        assertNext(b);
        var otherUser = createUser("other@example.com");
        assertThat(delivery.prepareDueDelivery(otherUser, MONDAY).orElseThrow().letterId())
                .isEqualTo(a.getId());
    }

    @Test
    void missingSubscriptionIsNotEligible() {
        letter("A", 1000);
        var unsubscribed = users.saveAndFlush(new User("unsubscribed@example.com"));
        assertThat(delivery.prepareDueDelivery(unsubscribed.getId(), MONDAY)).isEmpty();
    }

    @Test
    void completedDeliveryCanBeRecordedAfterPause() {
        letter("A", 1000);
        var plan = prepare(MONDAY);
        delivery.start(plan.deliveryId());
        subscriptionService.pause(userId);
        delivery.markSent(plan.deliveryId(), MONDAY.plusSeconds(1));
        assertThat(progress.sentLetters(userId)).hasSize(1);
    }

    @Test
    void replayingOlderSlotCannotPrepareAnotherLetter() {
        letter("A", 1000);
        letter("B", 2000);
        send(MONDAY.plus(Duration.ofDays(1)));
        assertThat(delivery.prepareDueDelivery(userId, MONDAY)).isEmpty();
        assertThat(deliveries.count()).isEqualTo(1);
    }

    @Test
    void duplicateSortOrderRollsBackBothPositions() {
        Letter a = letter("A", 1000);
        Letter b = letter("B", 2000);
        assertThatThrownBy(() -> curriculum.moveTopic(a.getTopic().getId(), 2000))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThat(letters.findById(a.getId()).orElseThrow().getSortOrder()).isEqualTo(1000);
        assertThat(topics.findById(a.getTopic().getId()).orElseThrow().getSortOrder())
                .isEqualTo(1000);
        assertThat(letters.findById(b.getId()).orElseThrow().getSortOrder()).isEqualTo(2000);
    }

    @Test
    void flywayAndHealthAreVerifiedAgainstRealPostgres() {
        assertThat(jdbc.queryForList(
                        "select version from flyway_schema_history where success order by installed_rank",
                        String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
        var response = http.getForEntity("/actuator/health", String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).contains("\"status\":\"UP\"");
    }

    private void assertConstraint(String name, org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action)
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasStackTraceContaining(name);
    }
}

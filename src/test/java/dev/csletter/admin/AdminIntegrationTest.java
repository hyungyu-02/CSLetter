package dev.csletter.admin;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import dev.csletter.auth.*;
import dev.csletter.curriculum.*;
import dev.csletter.email.*;
import dev.csletter.generation.LlmCallBudget;
import dev.csletter.scheduler.AutomationService;
import dev.csletter.settings.RuntimeSettings;
import dev.csletter.subscription.*;
import dev.csletter.user.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(
        properties = {
            "csletter.email.link-secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "csletter.email.min-interval-millis=0",
            "csletter.admin.emails= Boss@Example.com ,second@example.com",
            "csletter.generation.calls-enabled=true",
            "csletter.generation.daily-call-limit=2"
        })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Import(AdminIntegrationTest.Config.class)
class AdminIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
    }
    /** 월요일 08:00 KST */
    static final Instant MONDAY = Instant.parse("2026-11-01T23:00:00Z");

    static class TestClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(MONDAY);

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

    static class TestMail implements LetterMailProvider {
        final AtomicReference<ProviderResult> next = new AtomicReference<>();
        final List<String> keys = Collections.synchronizedList(new ArrayList<>());
        Runnable afterSend = () -> {};

        public String name() {
            return "resend";
        }

        public boolean supportsIdempotency() {
            return true;
        }

        public ProviderResult send(String payload, String key) {
            keys.add(key);
            afterSend.run();
            var result = next.get();
            return result != null ? result : ProviderResult.accepted("msg-" + key.replace('/', '-'));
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
        TestMail testMail() {
            return new TestMail();
        }
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MockMvc mvc;

    @Autowired
    UserRepository users;

    @Autowired
    TestClock clock;

    @Autowired
    TestMail mail;

    @Autowired
    SubscriptionService subscriptions;

    @Autowired
    TopicRepository topics;

    @Autowired
    CurriculumService curriculum;

    @Autowired
    AutomationService automation;

    @Autowired
    RuntimeSettings settings;

    @Autowired
    LlmCallBudget budget;

    @Autowired
    RecipientPolicy recipients;

    @Autowired
    JdbcMagicLinkService links;

    UserPrincipal admin, member;

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE runtime_settings, admin_audit_log, recipient_suppressions, llm_daily_usage, topics, users CASCADE");
        jdbc.execute("TRUNCATE email_provider_limits, auth_rate_limits, auth_tokens");
        clock.now.set(MONDAY);
        mail.next.set(null);
        mail.keys.clear();
        mail.afterSend = () -> {};
        admin = account("boss@example.com");
        member = account("member@example.com");
    }

    UserPrincipal account(String email) {
        var saved = users.saveAndFlush(new User(email));
        jdbc.update(
                "UPDATE users SET email_verified_at=? WHERE id=?",
                Timestamp.from(MONDAY.minusSeconds(1)),
                saved.getId());
        return new UserPrincipal(saved.getId(), email);
    }

    void subscribe(UserPrincipal who) {
        subscriptions.create(who.userId(), List.of(DayOfWeek.MONDAY));
        jdbc.update(
                "UPDATE subscriptions SET schedule_changed_at=? WHERE user_id=?",
                Timestamp.from(MONDAY.minusSeconds(60)),
                who.userId());
    }

    UUID letter(long order) {
        var topic = topics.saveAndFlush(new Topic("자료구조", "배열이란? " + order, order));
        curriculum.publish(topic.getId(), "배열 " + order, "## 핵심\n설명");
        return topic.getId();
    }

    ResultActions as(UserPrincipal who, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(user(who)).with(csrf()).sessionAttr(AdminAccess.LOGIN_AT, clock.instant()));
    }

    ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
        return as(admin, request.contentType("application/json").content(body));
    }

    String deliveryStatus(UserPrincipal who) {
        return jdbc.queryForObject("SELECT status FROM letter_deliveries WHERE user_id=?", String.class, who.userId());
    }

    List<String> actions() {
        return jdbc.queryForList("SELECT action FROM admin_audit_log ORDER BY created_at,action", String.class);
    }

    @Test
    void onlyRecentlyLoggedInAdminsMayUseTheApi() throws Exception {
        mvc.perform(get("/api/admin/overview")).andExpect(status().isUnauthorized());
        as(member, get("/api/admin/overview"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        as(
                        member,
                        put("/api/admin/settings/DELIVERY_PAUSED")
                                .contentType("application/json")
                                .content("{\"value\":1}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/overview").with(user(admin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_LOGIN_REQUIRED"));
        mvc.perform(get("/api/admin/overview")
                        .with(user(admin))
                        .sessionAttr(AdminAccess.LOGIN_AT, MONDAY.minus(Duration.ofHours(12))))
                .andExpect(status().isForbidden());
        as(admin, get("/api/admin/overview")).andExpect(status().isOk());
        mvc.perform(post("/api/admin/members/" + member.userId() + "/pause")
                        .with(user(admin))
                        .sessionAttr(AdminAccess.LOGIN_AT, MONDAY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN")); // CSRF
    }

    @Test
    void magicLinkLoginOpensTheAdminApi() throws Exception {
        var token = links.generate(
                new org.springframework.security.authentication.ott.GenerateOneTimeTokenRequest("boss@example.com"));
        var session = (MockHttpSession) mvc.perform(post("/api/auth/magic-links/verify")
                        .param("token", token.getTokenValue())
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession();
        mvc.perform(get("/api/admin/overview").session(session)).andExpect(status().isOk());
        clock.now.set(MONDAY.plus(Duration.ofHours(13)));
        mvc.perform(get("/api/admin/overview").session(session))
                .andExpect(jsonPath("$.code").value("ADMIN_LOGIN_REQUIRED"));
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk());
    }

    @Test
    void pageShellIsPublicButHoldsNoData() throws Exception {
        mvc.perform(get("/admin")).andExpect(redirectedUrl("/admin/index.html"));
        for (String path : List.of("/admin/index.html", "/admin/admin.js", "/admin/charts.js", "/admin/admin.css"))
            mvc.perform(get(path)).andExpect(status().isOk());
    }

    @Test
    void meTellsThePageWhichStateTheMemberIsIn() throws Exception {
        mvc.perform(get("/api/me").with(user(member)))
                .andExpect(jsonPath("$.subscription").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.admin").value(false));
        subscribe(member);
        subscriptions.pauseSubscription(member.userId());
        mvc.perform(get("/api/me").with(user(member)))
                .andExpect(jsonPath("$.subscription").value("PAUSED"));
        mvc.perform(get("/api/me").with(user(admin)))
                .andExpect(jsonPath("$.admin").value(true));
    }

    @Test
    void blockedMembersCannotResumeOrSubscribe() throws Exception {
        subscribe(member);
        recipients.suppress(member.email(), "BOUNCED");
        recipients.suppress(admin.email(), "BOUNCED");
        mvc.perform(patch("/api/me/subscription/resume").with(user(member)).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECIPIENT_BLOCKED"));
        assertThat(subscriptions.get(member.userId()).status()).isEqualTo(SubscriptionStatus.PAUSED);
        mvc.perform(post("/api/me/subscription")
                        .with(user(admin))
                        .with(csrf())
                        .contentType("application/json")
                        .content("{\"weekdays\":[\"MONDAY\"],\"consent\":true}"))
                .andExpect(jsonPath("$.code").value("RECIPIENT_BLOCKED"));
    }

    @Test
    void mistypedAddressesShowAPageButTheApiKeepsItsCodes() throws Exception {
        for (String path : List.of("/admin/", "/archive", "/archive/", "/auth", "/subscription/"))
            mvc.perform(get(path)).andExpect(redirectedUrl("/" + path.split("/")[1] + "/index.html"));
        mvc.perform(get("/nope").accept("text/html")).andExpect(status().isNotFound());
        mvc.perform(get("/nope")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").accept("text/html")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/prometheus").accept("text/html")).andExpect(status().isUnauthorized());
    }

    @Test
    void everyReadViewWorksWithDataAndWithoutIt() throws Exception {
        for (String path : List.of("overview", "stats", "topics", "deliveries", "runs", "settings", "audit"))
            as(admin, get("/api/admin/" + path)).andExpect(status().isOk());
        subscribe(member);
        UUID topic = letter(1000);
        automation.delivery();
        as(admin, get("/api/admin/overview"))
                .andExpect(jsonPath("$.members.total").value(2))
                .andExpect(jsonPath("$.members.active").value(1))
                .andExpect(jsonPath("$.deliveries.sentToday").value(1))
                .andExpect(jsonPath("$.runs[0].accepted").value(1))
                .andExpect(jsonPath("$.content.runway").value(0));
        as(admin, get("/api/admin/stats?days=7"))
                .andExpect(jsonPath("$.daily.length()").value(7))
                .andExpect(jsonPath("$.daily[6].day").value("2026-11-02"))
                .andExpect(jsonPath("$.daily[6].sent").value(1))
                .andExpect(jsonPath("$.weekdays[0].count").value(1))
                .andExpect(jsonPath("$.progress[1].count").value(1));
        send(post("/api/admin/members/search"), "{\"email\":\"MEMBER@\",\"state\":\"ACTIVE\",\"page\":0}")
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].received").value(1));
        send(post("/api/admin/members/search"), "{\"email\":\"%\",\"state\":\"\",\"page\":0}")
                .andExpect(jsonPath("$.total").value(0));
        as(admin, get("/api/admin/members/" + member.userId()))
                .andExpect(jsonPath("$.weekdays").value("MONDAY"))
                .andExpect(jsonPath("$.deliveries.length()").value(1));
        as(admin, get("/api/admin/topics?q=배열&status=GENERATED&category=자료구조"))
                .andExpect(jsonPath("$.items[0].sent").value(1));
        as(admin, get("/api/admin/topics/" + topic))
                .andExpect(jsonPath("$.revisions[0].html").value(org.hamcrest.Matchers.containsString("<h2>핵심</h2>")));
        for (String state : List.of("SENT", "HELD", "WAITING", "UNDELIVERED"))
            as(admin, get("/api/admin/deliveries?state=" + state))
                    .andExpect(jsonPath("$.total").value(state.equals("SENT") ? 1 : 0));
        as(admin, get("/api/admin/deliveries?state=x")).andExpect(status().isBadRequest());
        as(admin, get("/api/admin/members/" + UUID.randomUUID())).andExpect(status().isNotFound());
    }

    @Test
    void pausingDeliveryStopsMidRunAndResumingFinishesTheSameDay() throws Exception {
        var other = account("other@example.com");
        subscribe(member);
        subscribe(other);
        letter(1000);
        mail.afterSend = () -> settings.set(RuntimeSettings.Key.DELIVERY_PAUSED, 1);
        automation.delivery();
        assertThat(mail.keys).hasSize(1);
        clock.now.set(MONDAY.plusSeconds(3600));
        automation.recover();
        assertThat(mail.keys).hasSize(1);
        mail.afterSend = () -> {};
        send(put("/api/admin/settings/DELIVERY_PAUSED"), "{\"value\":null}").andExpect(status().isNoContent());
        clock.now.set(MONDAY.plusSeconds(3700));
        automation.recover();
        assertThat(mail.keys).hasSize(2).doesNotHaveDuplicates();
        assertThat(jdbc.queryForObject("SELECT status FROM scheduled_job_runs", String.class))
                .isEqualTo("COMPLETED");
    }

    @Test
    void pausedDeliveryAlsoHoldsPendingRetriesAndManualResend() throws Exception {
        subscribe(member);
        letter(1000);
        mail.next.set(ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "PROVIDER_5XX"));
        automation.delivery();
        mail.next.set(null);
        settings.set(RuntimeSettings.Key.DELIVERY_PAUSED, 1);
        clock.now.set(MONDAY.plusSeconds(600));
        automation.recover();
        assertThat(deliveryStatus(member)).isEqualTo("FAILED");
        UUID id = jdbc.queryForObject("SELECT id FROM letter_deliveries", UUID.class);
        as(admin, post("/api/admin/deliveries/" + id + "/resend"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DELIVERY_PAUSED"));
        settings.set(RuntimeSettings.Key.DELIVERY_PAUSED, null);
        automation.recover();
        assertThat(deliveryStatus(member)).isEqualTo("SENT");
    }

    @Test
    void rejectedDeliveryCanBeResentWithANewKeyButUnknownKeepsItsKey() throws Exception {
        subscribe(member);
        letter(1000);
        mail.next.set(ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "TIMEOUT"));
        automation.delivery();
        UUID id = jdbc.queryForObject("SELECT id FROM letter_deliveries", UUID.class);
        mail.next.set(ProviderResult.failure(ProviderResult.Kind.PERMANENT, "REJECTED"));
        as(admin, post("/api/admin/deliveries/" + id + "/resend"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.failureKind").value("PERMANENT"));
        assertThat(mail.keys.get(1)).isEqualTo(mail.keys.get(0));
        as(admin, get("/api/admin/deliveries?state=HELD"))
                .andExpect(jsonPath("$.total").value(1));
        mail.next.set(null);
        as(admin, post("/api/admin/deliveries/" + id + "/resend"))
                .andExpect(jsonPath("$.status").value("SENT"));
        assertThat(mail.keys.get(2)).isNotEqualTo(mail.keys.get(0));
        as(admin, post("/api/admin/deliveries/" + id + "/resend"))
                .andExpect(jsonPath("$.code").value("ALREADY_SENT"));
        assertThat(actions()).containsOnly("DELIVERY_RESEND");
    }

    @Test
    void resendLeavesAPausedMembersFailureUntouched() throws Exception {
        subscribe(member);
        letter(1000);
        mail.next.set(ProviderResult.failure(ProviderResult.Kind.PERMANENT, "REJECTED"));
        automation.delivery();
        subscriptions.pauseSubscription(member.userId());
        UUID id = jdbc.queryForObject("SELECT id FROM letter_deliveries", UUID.class);
        as(admin, post("/api/admin/deliveries/" + id + "/resend"))
                .andExpect(jsonPath("$.code").value("RECIPIENT_NOT_RECEIVABLE"));
        assertThat(jdbc.queryForObject("SELECT failure_kind FROM delivery_dispatches", String.class))
                .isEqualTo("PERMANENT");
        assertThat(mail.keys).hasSize(1);
    }

    @Test
    void missedDeliveryCanStartLaterTheSameDayOnlyOnce() throws Exception {
        subscribe(member);
        letter(1000);
        clock.now.set(MONDAY.minusSeconds(3600));
        as(admin, post("/api/admin/jobs/DELIVERY/start"))
                .andExpect(jsonPath("$.code").value("BEFORE_SLOT"));
        clock.now.set(MONDAY.plus(Duration.ofHours(5)));
        automation.catchUpDelivery();
        assertThat(mail.keys).isEmpty();
        as(admin, post("/api/admin/jobs/DELIVERY/start")).andExpect(status().isAccepted());
        for (int i = 0;
                i < 100
                        && !jdbc.queryForObject("SELECT status FROM scheduled_job_runs", String.class)
                                .equals("COMPLETED");
                i++) Thread.sleep(50);
        assertThat(deliveryStatus(member)).isEqualTo("SENT");
        as(admin, post("/api/admin/jobs/DELIVERY/start"))
                .andExpect(jsonPath("$.code").value("ALREADY_STARTED"));
        clock.now.set(MONDAY.plus(Duration.ofDays(5)));
        as(admin, post("/api/admin/jobs/DELIVERY/start"))
                .andExpect(jsonPath("$.code").value("NOT_A_WEEKDAY"));
        as(admin, post("/api/admin/jobs/GENERATION/start"))
                .andExpect(jsonPath("$.code").value("PROVIDER_DISABLED"));
        as(admin, post("/api/admin/jobs/OTHER/start")).andExpect(status().isBadRequest());
    }

    @Test
    void memberControlsRespectBlocksAndLeaveNoEmailInTheAuditLog() throws Exception {
        subscribe(member);
        String path = "/api/admin/members/" + member.userId();
        as(admin, post(path + "/pause")).andExpect(status().isNoContent());
        as(admin, post(path + "/resume")).andExpect(status().isNoContent());
        send(put(path + "/weekdays"), "{\"weekdays\":[\"FRIDAY\",\"TUESDAY\"]}").andExpect(status().isNoContent());
        send(put(path + "/weekdays"), "{\"weekdays\":[]}").andExpect(status().isBadRequest());
        assertThat(subscriptions.get(member.userId()).status()).isEqualTo(SubscriptionStatus.ACTIVE);
        recipients.suppress(member.email(), "BOUNCED");
        as(admin, post(path + "/resume")).andExpect(jsonPath("$.code").value("MEMBER_BLOCKED"));
        as(admin, post(path + "/unblock")).andExpect(status().isNoContent());
        assertThat(recipients.blocked(member.email())).isFalse();
        assertThat(subscriptions.get(member.userId()).status()).isEqualTo(SubscriptionStatus.PAUSED);
        recipients.suppress(member.email(), "COMPLAINED");
        as(admin, post(path + "/unblock")).andExpect(jsonPath("$.code").value("COMPLAINT_IS_FINAL"));
        assertThat(jdbc.queryForList("SELECT detail FROM admin_audit_log WHERE detail LIKE '%@%'"))
                .isEmpty();
    }

    @Test
    void deletingAMemberNeedsTheExactEmailAndErasesAuditLinks() throws Exception {
        subscribe(member);
        String path = "/api/admin/members/" + member.userId();
        as(admin, post(path + "/pause"));
        send(delete(path), "{\"email\":\"other@example.com\"}")
                .andExpect(jsonPath("$.code").value("CONFIRMATION_MISMATCH"));
        assertThat(users.existsById(member.userId())).isTrue();
        send(delete(path), "{\"email\":\"member@example.com\"}").andExpect(status().isNoContent());
        assertThat(users.existsById(member.userId())).isFalse();
        assertThat(actions()).containsExactlyInAnyOrder("MEMBER_PAUSE", "MEMBER_DELETE");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM admin_audit_log WHERE target_id IS NOT NULL", Integer.class))
                .isZero();
        send(delete("/api/admin/members/" + admin.userId()), "{\"email\":\"boss@example.com\"}")
                .andExpect(jsonPath("$.code").value("ADMIN_ACCOUNT"));
    }

    @Test
    void newOrMovedTopicsCannotBlockPublishedLetters() throws Exception {
        letter(5000);
        String body = "{\"category\":\"네트워크\",\"question\":\"TCP란?\",\"sortOrder\":%s,\"sources\":[\"%s\"]}",
                url = "https://www.rfc-editor.org/rfc/rfc9293";
        send(post("/api/admin/topics"), body.formatted("1000", url))
                .andExpect(jsonPath("$.code").value("ORDER_BEFORE_PUBLISHED"));
        send(post("/api/admin/topics"), body.formatted("null", "https://evil.example/x"))
                .andExpect(status().isBadRequest());
        send(post("/api/admin/topics"), body.formatted("null", url)).andExpect(status().isCreated());
        UUID added = jdbc.queryForObject("SELECT id FROM topics WHERE sort_order=6000", UUID.class);
        send(put("/api/admin/topics/" + added + "/order"), "{\"sortOrder\":4000}")
                .andExpect(jsonPath("$.code").value("ORDER_BEFORE_PUBLISHED"));
        send(put("/api/admin/topics/" + added + "/order"), "{\"sortOrder\":7000}")
                .andExpect(status().isNoContent());
        send(post("/api/admin/topics"), body.formatted("7000", url)).andExpect(status().isConflict());
        as(admin, post("/api/admin/topics/" + added + "/generate"))
                .andExpect(jsonPath("$.code").value("PROVIDER_DISABLED"));
    }

    @Test
    void revisingUpdatesTheArchiveButNotTheDeliveryAndRejectsStaleEdits() throws Exception {
        subscribe(member);
        UUID topic = letter(1000);
        automation.delivery();
        String path = "/api/admin/topics/" + topic + "/revisions";
        send(post(path), "{\"baseRevision\":1,\"title\":\"새 제목\",\"markdown\":\"새 본문\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.revision").value(2));
        send(post(path), "{\"baseRevision\":1,\"title\":\"늦은 제목\",\"markdown\":\"늦은 본문\"}")
                .andExpect(jsonPath("$.code").value("LETTER_CHANGED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_revisions", Integer.class))
                .isEqualTo(2);
        send(post(path), "{\"baseRevision\":2,\"title\":\"제목\",\"markdown\":\" \"}")
                .andExpect(jsonPath("$.code").value("EMPTY_LETTER"));
        mvc.perform(get("/api/me/letters").with(user(member)))
                .andExpect(jsonPath("$[0].title").value("새 제목"));
        assertThat(jdbc.queryForObject(
                        "SELECT r.revision FROM letter_deliveries d JOIN letter_revisions r ON r.id=d.revision_id",
                        Integer.class))
                .isEqualTo(1);
        send(post("/api/admin/preview"), "{\"markdown\":\"<script>x</script>**굵게**\"}")
                .andExpect(jsonPath("$.html")
                        .value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<script"))));
    }

    @Test
    void archivingIsRefusedWhileADeliveryIsUnfinished() throws Exception {
        subscribe(member);
        UUID topic = letter(1000);
        mail.next.set(ProviderResult.failure(ProviderResult.Kind.RETRYABLE, "PROVIDER_5XX"));
        automation.delivery();
        as(admin, post("/api/admin/topics/" + topic + "/archive"))
                .andExpect(jsonPath("$.code").value("UNSENT_DELIVERIES_EXIST"));
        mail.next.set(null);
        clock.now.set(MONDAY.plusSeconds(600));
        automation.recover();
        as(admin, post("/api/admin/topics/" + topic + "/archive")).andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT status FROM letters", String.class))
                .isEqualTo("ARCHIVED");
    }

    @Test
    void limitsAndSwitchesApplyWithoutRestart() throws Exception {
        budget.reserve();
        budget.reserve();
        assertThatThrownBy(budget::reserve).hasMessage("LLM_DAILY_LIMIT");
        send(put("/api/admin/settings/LLM_DAILY_CALL_LIMIT"), "{\"value\":3}").andExpect(status().isNoContent());
        budget.reserve();
        send(put("/api/admin/settings/LLM_CALLS_PAUSED"), "{\"value\":1}").andExpect(status().isNoContent());
        assertThatThrownBy(budget::reserve).hasMessage("LLM_CALLS_STOPPED");
        send(put("/api/admin/settings/LLM_DAILY_CALL_LIMIT"), "{\"value\":0}").andExpect(status().isBadRequest());
        send(put("/api/admin/settings/UNKNOWN"), "{\"value\":1}").andExpect(status().isBadRequest());
        send(put("/api/admin/settings/LLM_DAILY_CALL_LIMIT"), "{\"value\":null}")
                .andExpect(status().isNoContent());
        assertThat(budget.limit()).isEqualTo(2);
        as(admin, get("/api/admin/audit"))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[0].admin").value("boss@example.com"));
        send(put("/api/admin/settings/AUTH_GLOBAL_LIMIT"), "{\"value\":1}").andExpect(status().isNoContent());
        String consent = "&privacyConsent=true&overseasConsent=true&ageConfirmed=true";
        mvc.perform(post("/api/auth/magic-links?email=a@example.com" + consent).with(csrf()));
        mvc.perform(post("/api/auth/magic-links?email=b@example.com" + consent).with(csrf()))
                .andExpect(status().isTooManyRequests());
    }
}

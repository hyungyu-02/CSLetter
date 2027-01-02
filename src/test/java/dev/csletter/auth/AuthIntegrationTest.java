package dev.csletter.auth;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.user.*;
import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.ott.*;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers
@Import(AuthIntegrationTest.Config.class)
class AuthIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17").withDatabaseName("csletter_auth_test");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        CaptureMail captureMail() {
            return new CaptureMail();
        }

        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock();
        }
    }

    static class MutableClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>();

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    static class CaptureMail implements AuthMailSender {
        final List<Mail> messages = Collections.synchronizedList(new ArrayList<>());
        volatile boolean fail;

        @Override
        public void send(String email, String link) {
            messages.add(new Mail(email, link));
            if (fail) throw new IllegalStateException("SIMULATED_MAIL_FAILURE");
        }

        Mail last() {
            return messages.getLast();
        }
    }

    record Mail(String email, String link) {
        String token() {
            return URI.create(link).getFragment().substring("token=".length());
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper json;

    @Autowired
    CaptureMail mail;

    @Autowired
    MutableClock clock;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcMagicLinkService tokens;

    @Autowired
    RateLimitService limits;

    @LocalServerPort
    int port;

    private static final Instant START = Instant.parse("2026-10-09T14:00:00Z");

    @BeforeEach
    void reset() {
        jdbc.execute(
                "TRUNCATE llm_attempt_budgets, auth_mail_requests, recipient_suppressions, llm_daily_usage, scheduled_delivery_targets, scheduled_job_runs, development_generation_topics, generation_calls, generation_sources, generation_attempts, topic_generation_jobs, topic_sources, generation_provider_limits, email_suppressions, email_provider_events, delivery_dispatches, email_provider_limits, development_mail_users, auth_tokens, auth_rate_limits, letter_deliveries, letter_revisions, letters, topics, subscription_schedules, subscriptions, users");
        mail.messages.clear();
        mail.fail = false;
        clock.now.set(START);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"privacyConsent", "overseasConsent", "ageConfirmed"})
    void missingRequiredConsentDoesNotCreateTokenOrSendMail(String missing) throws Exception {
        var browser = new Browser();
        var request = post("/api/auth/magic-links")
                .session(browser.session)
                .header(browser.header, browser.csrf)
                .param("email", "student@example.com");
        for (String field : List.of("privacyConsent", "overseasConsent", "ageConfirmed"))
            if (!field.equals(missing)) request.param(field, "true");
        mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CONSENT_REQUIRED"));
        assertThat(mail.messages).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_tokens", Integer.class))
                .isZero();
    }

    @Test
    void consentVersionIsPersistedOnlyAfterConsumingConsentedToken() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        assertThat(users.findByEmail("student@example.com")).isEmpty();
        browser.verify(raw).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT privacy_version FROM users", String.class))
                .isEqualTo(PrivacyNotice.VERSION);
    }

    @Test
    void preUpgradeTokenWithoutConsentCannotCreateAccount() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        jdbc.update("UPDATE auth_tokens SET privacy_version=NULL");
        browser.verify(raw).andExpect(status().isUnauthorized());
        assertThat(users.findByEmail("student@example.com")).isEmpty();
    }

    @Test
    void globalMailLimitAppliesAcrossDifferentAddressesAndIps() throws Exception {
        // 기본 상한 300 중 270건을 이미 쓴 상태에서 시작합니다.
        jdbc.update(
                "INSERT INTO auth_rate_limits(bucket_key,window_started_at,request_count) VALUES(?,?,270)",
                TokenSecrets.hash("generate-global:all"),
                java.sql.Timestamp.from(START));
        var browser = new Browser();
        for (int i = 0; i < 31; i++) {
            final int index = i;
            var result = mvc.perform(post("/api/auth/magic-links")
                    .session(browser.session)
                    .header(browser.header, browser.csrf)
                    .with(r -> {
                        r.setRemoteAddr("198.51.100." + (index + 1));
                        return r;
                    })
                    .param("email", "request" + i + "@example.com")
                    .param("privacyConsent", "true")
                    .param("overseasConsent", "true")
                    .param("ageConfirmed", "true"));
            if (i < 30) result.andExpect(status().isAccepted());
            else result.andExpect(status().isTooManyRequests());
        }
        assertThat(mail.messages).hasSize(30);
    }

    final class Browser {
        MockHttpSession session;
        String header;
        String csrf;

        Browser() throws Exception {
            refreshCsrf();
        }

        void refreshCsrf() throws Exception {
            var request = get("/api/auth/csrf");
            if (session != null) request.session(session);
            var result = mvc.perform(request).andExpect(status().isOk()).andReturn();
            session = (MockHttpSession) result.getRequest().getSession();
            var node = json.readTree(result.getResponse().getContentAsString());
            header = node.get("headerName").asText();
            csrf = node.get("token").asText();
        }

        ResultActions request(String email) throws Exception {
            return mvc.perform(post("/api/auth/magic-links")
                    .session(session)
                    .header(header, csrf)
                    .param("email", email)
                    .param("privacyConsent", "true")
                    .param("overseasConsent", "true")
                    .param("ageConfirmed", "true"));
        }

        ResultActions verify(String token) throws Exception {
            return mvc.perform(post("/api/auth/magic-links/verify")
                    .session(session)
                    .header(header, csrf)
                    .param("token", token));
        }

        ResultActions preview(String token) throws Exception {
            return mvc.perform(post("/api/auth/magic-links/preview")
                    .session(session)
                    .header(header, csrf)
                    .param("token", token));
        }

        ResultActions me() throws Exception {
            return mvc.perform(get("/api/me").session(session));
        }
    }

    private String request(Browser browser, String email) throws Exception {
        browser.request(email)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value("MAGIC_LINK_REQUEST_ACCEPTED"));
        return mail.last().token();
    }

    @Test
    void signupIsDeferredUntilEmailOwnershipIsProven() throws Exception {
        var browser = new Browser();
        String token = request(browser, "student@example.com");
        assertThat(users.count()).isZero();
        browser.verify(token).andExpect(status().isOk());
        browser.me()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("student@example.com"))
                .andExpect(jsonPath("$.emailVerified").value(true))
                .andExpect(jsonPath("$.id").isNotEmpty());
        assertThat(users.count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from subscriptions", Integer.class))
                .isZero();
    }

    @Test
    void linkRequestedInOneBrowserLogsInAnotherDevice() throws Exception {
        var requester = new Browser();
        var phone = new Browser();
        String token = request(requester, "student@example.com");
        phone.verify(token).andExpect(status().isOk());
        phone.me().andExpect(status().isOk()).andExpect(jsonPath("$.email").value("student@example.com"));
        requester.me().andExpect(status().isUnauthorized());
    }

    @Test
    void loginReusesExistingUserAndVerifiesLegacyAccount() throws Exception {
        UUID existing = users.saveAndFlush(new User("student@example.com")).getId();
        var browser = new Browser();
        browser.verify(request(browser, "Student@Example.COM")).andExpect(status().isOk());
        browser.me().andExpect(jsonPath("$.id").value(existing.toString()));
        assertThat(users.count()).isEqualTo(1);
        assertThat(users.findById(existing).orElseThrow().getEmailVerifiedAt()).isEqualTo(START);
    }

    @Test
    void duplicateSignupRequestsDoNotCreateDuplicateUsers() throws Exception {
        var browser = new Browser();
        String first = request(browser, "student@example.com");
        String second = request(browser, "student@example.com");
        assertThat(users.count()).isZero();
        browser.verify(first).andExpect(status().isOk());
        browser.refreshCsrf();
        browser.verify(second).andExpect(status().isOk());
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void tokenIsUnpredictableAndOnlyItsHashIsStored() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        assertThat(raw.length()).isEqualTo(43);
        assertThat(jdbc.queryForObject(
                        "select count(*) from auth_tokens where token_hash = ?", Integer.class, TokenSecrets.hash(raw)))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from auth_tokens where token_hash = ?", Integer.class, raw))
                .isZero();
        assertThat(URI.create(mail.last().link()).getQuery()).isNull();
        assertThat(URI.create(mail.last().link()).getHost()).isEqualTo("localhost");
    }

    @Test
    void tokenCanBeConsumedOnlyOnce() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        browser.verify(raw).andExpect(status().isOk());
        browser.refreshCsrf();
        browser.verify(raw)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_MAGIC_LINK"));
        assertThat(jdbc.queryForObject("select count(*) from auth_tokens where consumed_at is not null", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void sameTokenConcurrentConsumptionHasOnlyOneWinner() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        var results = concurrently(() -> tokens.consume(consumeRequest(raw)) != null);
        assertThat(results).containsExactlyInAnyOrder(true, false);
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void differentTokensConcurrentSignupCreatesOneUser() throws Exception {
        var first = new Browser();
        var second = new Browser();
        String a = request(first, "student@example.com");
        String b = request(second, "STUDENT@example.com");
        var aRequest = consumeRequest(a);
        var bRequest = consumeRequest(b);
        var index = new java.util.concurrent.atomic.AtomicInteger();
        var results = concurrently(() -> tokens.consume(index.getAndIncrement() == 0 ? aRequest : bRequest) != null);
        assertThat(results).containsOnly(true);
        assertThat(users.count()).isEqualTo(1);
    }

    private OneTimeTokenAuthenticationToken consumeRequest(String raw) {
        return new OneTimeTokenAuthenticationToken(raw);
    }

    private <T> List<T> concurrently(Callable<T> action) throws Exception {
        CountDownLatch ready = new CountDownLatch(2), start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<T> gated = () -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
                return action.call();
            };
            var first = pool.submit(gated);
            var second = pool.submit(gated);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        }
    }

    @Test
    void tokenExpiresAtExactBoundary() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        clock.now.set(START.plus(Duration.ofMinutes(10)));
        browser.verify(raw)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_MAGIC_LINK"));
        assertThat(users.count()).isZero();
    }

    @Test
    void tokenExpiringWhileWaitingForEmailLockCannotBeConsumed() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        var consume = consumeRequest(raw);
        try (var connection = java.sql.DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {
            connection.setAutoCommit(false);
            try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,0))")) {
                lock.setString(1, "student@example.com");
                lock.execute();
            }
            var pool = Executors.newSingleThreadExecutor();
            try {
                var result = pool.submit(() -> tokens.consume(consume));
                org.awaitility.Awaitility.await()
                        .atMost(Duration.ofSeconds(5))
                        .until(() -> jdbc.queryForObject(
                                        "SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND NOT granted",
                                        Integer.class)
                                > 0);
                clock.now.set(START.plus(Duration.ofMinutes(10)));
                connection.commit();
                assertThat(result.get(10, TimeUnit.SECONDS)).isNull();
                assertThat(users.count()).isZero();
                assertThat(jdbc.queryForObject(
                                "SELECT count(*) FROM auth_tokens WHERE consumed_at IS NOT NULL", Integer.class))
                        .isZero();
            } finally {
                connection.rollback();
                pool.shutdownNow();
            }
        }
    }

    @Test
    void malformedAndUnknownTokensShareGenericResponse() throws Exception {
        var browser = new Browser();
        browser.verify("invalid")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_MAGIC_LINK"));
        browser.verify(TokenSecrets.random())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_MAGIC_LINK"));
        assertThat(users.count()).isZero();
    }

    @Test
    void getConfirmationDoesNotConsumeToken() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        mvc.perform(get("/auth/confirm.html").session(browser.session)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/magic-links/verify").session(browser.session))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select count(*) from auth_tokens where consumed_at is not null", Integer.class))
                .isZero();
        browser.verify(raw).andExpect(status().isOk());
    }

    @Test
    void csrfProtectsGenerationVerificationAndLogout() throws Exception {
        var browser = new Browser();
        mvc.perform(post("/api/auth/magic-links").session(browser.session).param("email", "student@example.com"))
                .andExpect(status().isForbidden());
        String raw = request(browser, "student@example.com");
        mvc.perform(post("/api/auth/magic-links/verify")
                        .session(browser.session)
                        .param("token", raw))
                .andExpect(status().isForbidden());
        browser.verify(raw).andExpect(status().isOk());
        mvc.perform(post("/api/auth/logout").session(browser.session)).andExpect(status().isForbidden());
        browser.me().andExpect(status().isOk());
    }

    @Test
    void loginRotatesSessionIdAndCsrfToken() throws Exception {
        var browser = new Browser();
        String oldId = browser.session.getId();
        String oldCsrf = browser.csrf;
        browser.verify(request(browser, "student@example.com")).andExpect(status().isOk());
        assertThat(oldId.equals(browser.session.getId())).isFalse();
        mvc.perform(post("/api/auth/logout").session(browser.session).header(browser.header, oldCsrf))
                .andExpect(status().isForbidden());
        browser.refreshCsrf();
        mvc.perform(post("/api/auth/logout").session(browser.session).header(browser.header, browser.csrf))
                .andExpect(status().isNoContent());
        assertThat(browser.session.isInvalid()).isTrue();
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void meUsesAuthenticatedPrincipalInsteadOfClientSuppliedUserId() throws Exception {
        UUID other = users.saveAndFlush(new User("other@example.com")).getId();
        var browser = new Browser();
        browser.verify(request(browser, "student@example.com")).andExpect(status().isOk());
        mvc.perform(get("/api/me")
                        .session(browser.session)
                        .param("userId", other.toString())
                        .header("X-User-Id", other.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("student@example.com"));
    }

    @Test
    void newAndExistingAccountsReceiveSameRequestResponse() throws Exception {
        users.saveAndFlush(new User("existing@example.com"));
        var browser = new Browser();
        String newResponse = browser.request("new@example.com")
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String existingResponse = browser.request("existing@example.com")
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(newResponse).isEqualTo(existingResponse);
        assertThat(mail.messages).hasSize(2);
        assertThat(users.count()).isEqualTo(1);
    }

    @Test
    void normalizedEmailHasSharedPersistentRateLimit() throws Exception {
        var browser = new Browser();
        request(browser, "student@example.com");
        request(browser, "STUDENT@EXAMPLE.COM");
        request(browser, " student@example.com ");
        browser.request("Student@example.com")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "900"));
        assertThat(mail.messages).hasSize(3);
        clock.now.set(START.plus(Duration.ofMinutes(15)));
        browser.request("student@example.com").andExpect(status().isAccepted());
    }

    @Test
    void generationIpLimitCannotBeBypassedByDifferentEmailsOrForwardedHeaders() throws Exception {
        var browser = new Browser();
        for (int i = 0; i < 50; i++) request(browser, "student" + i + "@example.com");
        mvc.perform(post("/api/auth/magic-links")
                        .session(browser.session)
                        .header(browser.header, browser.csrf)
                        .header("X-Forwarded-For", "198.51.100.12")
                        .param("email", "last@example.com"))
                .andExpect(status().isTooManyRequests());
        assertThat(mail.messages).hasSize(50);
    }

    @Test
    void previewShowsTargetEmailWithoutConsumingToken() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "Student@Example.COM");
        browser.preview(raw)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("student@example.com"));
        browser.preview(raw).andExpect(status().isOk());
        assertThat(users.findByEmail("student@example.com")).isEmpty();
        browser.verify(raw).andExpect(status().isOk());
        browser.refreshCsrf();
        browser.preview(raw)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVALID_MAGIC_LINK"));
    }

    @Test
    void previewRejectsExpiredUnknownAndCsrfLessRequests() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "student@example.com");
        mvc.perform(post("/api/auth/magic-links/preview")
                        .session(browser.session)
                        .param("token", raw))
                .andExpect(status().isForbidden());
        browser.preview("invalid").andExpect(status().isNotFound());
        browser.preview(TokenSecrets.random()).andExpect(status().isNotFound());
        clock.now.set(START.plus(Duration.ofMinutes(11)));
        browser.preview(raw).andExpect(status().isNotFound());
    }

    @Test
    void previewAttemptsAreLimitedPerIp() throws Exception {
        var browser = new Browser();
        for (int i = 0; i < 100; i++) browser.preview("invalid").andExpect(status().isNotFound());
        browser.preview("invalid").andExpect(status().isTooManyRequests());
    }

    @Test
    void verificationAttemptsAreLimitedEvenWhenAuthenticationFails() throws Exception {
        var browser = new Browser();
        for (int i = 0; i < 100; i++) browser.verify("invalid").andExpect(status().isUnauthorized());
        browser.verify("invalid").andExpect(status().isTooManyRequests());
        assertThat(users.count()).isZero();
    }

    @Test
    void mailFailureRevokesTokenAndCreatesNoUser() throws Exception {
        var browser = new Browser();
        mail.fail = true;
        browser.request("student@example.com")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AUTH_MAIL_UNAVAILABLE"));
        browser.verify(mail.last().token()).andExpect(status().isUnauthorized());
        assertThat(users.count()).isZero();
    }

    @Test
    void failedAccountCreationRollsBackTokenConsumption() throws Exception {
        var browser = new Browser();
        String raw = request(browser, "blocked@example.com");
        var consume = consumeRequest(raw);
        // 이 제약은 테스트 DB에서 트랜잭션 중간 실패를 강제로 만드는 용도입니다.
        jdbc.execute(
                "alter table users add constraint test_auth_insert_failure check (email <> 'blocked@example.com')");
        try {
            assertThatThrownBy(() -> tokens.consume(consume))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject(
                            "select count(*) from auth_tokens where consumed_at is not null", Integer.class))
                    .isZero();
            assertThat(users.count()).isZero();
        } finally {
            jdbc.execute("alter table users drop constraint test_auth_insert_failure");
        }
        browser.verify(raw).andExpect(status().isOk());
    }

    @Test
    void concurrentRateLimitChecksNeverExceedMaximum() throws Exception {
        CountDownLatch ready = new CountDownLatch(6), start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(6)) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                results.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
                    return limits.allow("test", "same-subject", 3);
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            int allowed = 0;
            for (var result : results) if (result.get(20, TimeUnit.SECONDS)) allowed++;
            assertThat(allowed).isEqualTo(3);
        }
    }

    @Test
    void invalidEmailCreatesNoToken() throws Exception {
        var browser = new Browser();
        browser.request("not-an-email")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_EMAIL"));
        assertThat(jdbc.queryForObject("select count(*) from auth_tokens", Integer.class))
                .isZero();
    }

    @Test
    void hostHeaderCannotPoisonMailLink() throws Exception {
        var browser = new Browser();
        mvc.perform(post("/api/auth/magic-links")
                        .session(browser.session)
                        .header(browser.header, browser.csrf)
                        .header("Host", "attacker.example")
                        .param("email", "student@example.com")
                        .param("privacyConsent", "true")
                        .param("overseasConsent", "true")
                        .param("ageConfirmed", "true"))
                .andExpect(status().isAccepted());
        assertThat(URI.create(mail.last().link()).getHost()).isEqualTo("localhost");
    }

    @Test
    void csrfEndpointLimitsSessionCreationRequests() throws Exception {
        for (int i = 0; i < 300; i++) mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk());
        mvc.perform(get("/api/auth/csrf")).andExpect(status().isTooManyRequests());
    }

    @Test
    void securityHeadersAndUnauthenticatedAccessAreVerified() throws Exception {
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/auth/index.html"))
                .andExpect(status().isOk())
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    void onlyLoggedInSessionsLastThirtyDays() throws Exception {
        var browser = new Browser();
        assertThat(browser.session.getMaxInactiveInterval()).isLessThanOrEqualTo(1800);
        String raw = request(browser, "student@example.com");
        var session = browser.verify(raw)
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);
        assertThat(session.getMaxInactiveInterval()).isEqualTo((int) SecurityConfig.LOGIN_SESSION.toSeconds());
    }

    @Test
    void fullHttpFlowVerifiesCookieFlagsLoginSessionAndLogout() throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER);
        HttpClient client = HttpClient.newBuilder().cookieHandler(cookies).build();
        String base = "http://localhost:" + port;
        var csrfResponse = client.send(
                HttpRequest.newBuilder(URI.create(base + "/api/auth/csrf"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(csrfResponse.statusCode()).isEqualTo(200);
        String cookie = csrfResponse.headers().firstValue("set-cookie").orElseThrow();
        assertThat(cookie.contains("HttpOnly")).isTrue();
        assertThat(cookie.contains("SameSite=Lax")).isTrue();
        assertThat(cookie.startsWith("CSLETTER_SESSION=")).isTrue();
        assertThat(cookie).contains("Max-Age=" + SecurityConfig.LOGIN_SESSION.toSeconds());
        var csrf = json.readTree(csrfResponse.body());
        assertThat(httpPost(
                                client,
                                base,
                                "/api/auth/magic-links",
                                "email=student%40example.com&privacyConsent=true&overseasConsent=true&ageConfirmed=true",
                                csrf)
                        .statusCode())
                .isEqualTo(202);
        assertThat(httpPost(
                                client,
                                base,
                                "/api/auth/magic-links/verify",
                                "token=" + mail.last().token(),
                                csrf)
                        .statusCode())
                .isEqualTo(200);
        var me = client.send(
                HttpRequest.newBuilder(URI.create(base + "/api/me")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(json.readTree(me.body()).get("email").asText()).isEqualTo("student@example.com");
        var newCsrf = client.send(
                HttpRequest.newBuilder(URI.create(base + "/api/auth/csrf"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(httpPost(client, base, "/api/auth/logout", "", json.readTree(newCsrf.body()))
                        .statusCode())
                .isEqualTo(204);
        assertThat(client.send(
                                HttpRequest.newBuilder(URI.create(base + "/api/me"))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.discarding())
                        .statusCode())
                .isEqualTo(401);
    }

    private HttpResponse<String> httpPost(
            HttpClient client, String base, String path, String body, com.fasterxml.jackson.databind.JsonNode csrf)
            throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create(base + path))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .header(
                                csrf.get("headerName").asText(),
                                csrf.get("token").asText())
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}

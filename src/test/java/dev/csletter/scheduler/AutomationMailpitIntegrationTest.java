package dev.csletter.scheduler;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.auth.UserPrincipal;
import dev.csletter.email.DevelopmentEmailFixture;
import dev.csletter.generation.DevelopmentGenerationFixture;
import dev.csletter.user.*;
import java.net.URI;
import java.net.http.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

/** 임시 PostgreSQL + 실제 Mailpit SMTP. 외부 OpenAI/Resend·운영 데이터에 접근하지 않습니다. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "csletter.scheduler.generation.enabled=true",
            "csletter.scheduler.delivery.enabled=true",
            "csletter.scheduler.recovery.enabled=true",
            "csletter.email.min-interval-millis=0",
            "csletter.email.link-secret=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@ActiveProfiles("local")
@Testcontainers
@Import(AutomationMailpitIntegrationTest.Config.class)
class AutomationMailpitIntegrationTest {
    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17");

    @Container
    static GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:v1.31.4").withExposedPorts(1025, 8025);

    @DynamicPropertySource
    static void setup(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", pg::getJdbcUrl);
        r.add("spring.datasource.username", pg::getUsername);
        r.add("spring.datasource.password", pg::getPassword);
        r.add("spring.mail.host", mailpit::getHost);
        r.add("spring.mail.port", () -> mailpit.getMappedPort(1025));
        r.add("csletter.auth.base-url", () -> "http://localhost");
    }

    @org.springframework.boot.test.web.server.LocalServerPort
    int appPort;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DevelopmentGenerationFixture generationFixture;

    @Autowired
    DevelopmentEmailFixture emailFixture;

    @Autowired
    AutomationScheduler automation;

    @Autowired
    DemoClock clock;

    @Autowired
    ObjectMapper json;

    @Test
    void virtualMondayAndWednesdayGenerateValidateAndSendHtmlViaRealMailpit() throws Exception {
        clock.now.set(Instant.parse("2026-10-11T00:00:00Z"));
        var user = users.saveAndFlush(new User("csletter-demo@example.com"));
        jdbc.update("UPDATE users SET email_verified_at=? WHERE id=?", Timestamp.from(clock.instant()), user.getId());
        var principal = new UserPrincipal(user.getId(), user.getEmail());
        generationFixture.create(principal);
        emailFixture.create(principal);
        clock.now.set(Instant.parse("2026-10-11T17:00:00Z"));
        automation.generate();
        automation.generate();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letters", Integer.class))
                .isEqualTo(1);
        clock.now.set(Instant.parse("2026-10-11T23:00:00Z"));
        automation.deliver();
        automation.deliver();
        automation.recover();
        clock.now.set(Instant.parse("2026-10-13T17:00:00Z"));
        automation.generate();
        clock.now.set(Instant.parse("2026-10-13T23:00:00Z"));
        automation.deliver();
        automation.deliver();
        automation.recover();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letters", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_deliveries WHERE status='SENT'", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM generation_attempts WHERE status='PASSED'", Integer.class))
                .isEqualTo(2);
        var http = HttpClient.newHttpClient();
        var health = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + appPort + "/actuator/health"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(json.readTree(health.body()).path("status").asText()).isEqualTo("UP");
        var forbidden = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + appPort + "/actuator/metrics"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(forbidden.statusCode()).isEqualTo(401);
        String base = "http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025);
        var response = http.send(
                HttpRequest.newBuilder(URI.create(base + "/api/v1/messages"))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        var messages = json.readTree(response.body());
        assertThat(messages.path("total").asInt()).isEqualTo(2);
        for (var message : messages.path("messages")) {
            String id = message.path("ID").asText();
            var body = http.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/v1/message/" + id))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            var email = json.readTree(body.body());
            // 토큰·링크 전체를 출력하거나 파일로 저장하지 않습니다.
            assertThat(email.path("HTML").asText()).contains("CSLetter", "Deque", "핵심 답변", "구독");
            assertThat(email.path("Text").asText()).contains("Deque", "핵심 답변");
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        DemoClock demoClock() {
            return new DemoClock();
        }
    }

    static class DemoClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-11T00:00:00Z"));

        public Instant instant() {
            return now.get();
        }

        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        public Clock withZone(ZoneId z) {
            return this;
        }
    }
}

package dev.csletter.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"management.server.port=0", "csletter.metrics.refresh-millis=3600000"})
// 테스트는 기본적으로 메트릭 익스포터를 끄므로 Prometheus 레지스트리를 명시적으로 켭니다.
@AutoConfigureObservability(tracing = false)
@ActiveProfiles("test")
@Testcontainers
class MetricsEndpointIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17").withDatabaseName("csletter_test");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @LocalServerPort
    int serverPort;

    @LocalManagementPort
    int managementPort;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ServiceMetrics metrics;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void prometheusIsServedOnlyOnManagementPortWithoutPersonalData() throws Exception {
        String email = "metrics-" + UUID.randomUUID() + "@example.com";
        jdbc.update(
                "INSERT INTO users(id,email,created_at,email_verified_at) VALUES(?,?,?,?)",
                UUID.randomUUID(),
                email,
                Timestamp.from(Instant.now()),
                Timestamp.from(Instant.now()));
        UUID topic = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO topics(id,category,question,sort_order,status,created_at) VALUES(?,?,?,?,'PENDING',CURRENT_TIMESTAMP)",
                topic,
                "운영체제·동시성",
                "메트릭 테스트 질문은 무엇인가요?",
                987654L);
        // 맨 앞 토픽의 마지막 실패가 알림 문구용 지표로 나갑니다.
        jdbc.update(
                "INSERT INTO topic_generation_jobs(topic_id,status,attempt_count,failure_stage,failure_code) VALUES(?,'DEFERRED',1,'RESEARCHER','LLM_BILLING_LIMIT')",
                topic);
        jdbc.update(
                "INSERT INTO auth_rate_limits(bucket_key,window_started_at,request_count) VALUES(encode(sha256(convert_to('generate-global:all','UTF8')),'hex'),now(),7)");
        metrics.refresh();

        var scrape = get(managementPort, "/actuator/prometheus");
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body())
                .contains("csletter_topics{application=\"csletter\",status=\"PENDING\"}")
                .contains("csletter_users{application=\"csletter\",state=\"verified\"}")
                .contains("csletter_generation_head{application=\"csletter\",field=\"sort_order\"} 987654.0")
                .contains(
                        "csletter_generation_head_failure{application=\"csletter\",code=\"LLM_BILLING_LIMIT\",job_status=\"DEFERRED\",stage=\"RESEARCHER\"} 1.0")
                .contains("csletter_llm_daily_limit{application=\"csletter\"}")
                .contains("csletter_auth_global_limit{application=\"csletter\"} 300.0")
                .contains("csletter_auth_global_requests{application=\"csletter\"} 7.0")
                .contains("csletter_metrics_refresh_timestamp_seconds")
                .doesNotContain(email);
        assertThat(get(managementPort, "/actuator/health").statusCode()).isEqualTo(200);

        // 공개 포트(Traefik 대상)에는 관리 엔드포인트가 없습니다.
        assertThat(get(serverPort, "/actuator/prometheus").statusCode()).isNotEqualTo(200);
        assertThat(get(serverPort, "/actuator/metrics").statusCode()).isNotEqualTo(200);
        assertThat(get(managementPort, "/actuator/metrics").statusCode()).isEqualTo(401);
    }

    private HttpResponse<String> get(int port, String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}

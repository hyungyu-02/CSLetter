package dev.csletter.auth;

import static org.assertj.core.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import java.util.Arrays;
import org.apache.catalina.valves.RemoteIpValve;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

/** 실제 Tomcat 연결 주소를 기준으로 신뢰/위조된 전달 헤더를 검증합니다. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "server.forward-headers-strategy=native", "server.tomcat.remoteip.internal-proxies=127\\.0\\.0\\.1",
            "server.tomcat.remoteip.remote-ip-header=x-forwarded-for",
                    "server.tomcat.remoteip.protocol-header=x-forwarded-proto"
        })
@ActiveProfiles("test")
@Testcontainers
class TrustedProxyIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:17");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ServletWebServerApplicationContext context;

    @LocalServerPort
    int port;

    RemoteIpValve valve;

    @BeforeEach
    void reset() {
        jdbc.execute("TRUNCATE auth_rate_limits");
        valve = Arrays.stream(((TomcatWebServer) context.getWebServer())
                        .getTomcat()
                        .getEngine()
                        .getPipeline()
                        .getValves())
                .filter(RemoteIpValve.class::isInstance)
                .map(RemoteIpValve.class::cast)
                .findFirst()
                .orElseThrow();
    }

    HttpResponse<String> request(String forwardedFor) throws Exception {
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/csrf"))
                                .header("X-Forwarded-For", forwardedFor)
                                .header("X-Forwarded-Proto", "https")
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void trustedTraefikAddressProvidesClientIpAndHttps() throws Exception {
        valve.setInternalProxies("127\\.0\\.0\\.1");
        var response = request("198.51.100.42");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT bucket_key FROM auth_rate_limits", String.class))
                .isEqualTo(TokenSecrets.hash("csrf-ip:198.51.100.42"));
        assertThat(response.headers().firstValue("Strict-Transport-Security")).isPresent();
    }

    @Test
    void directUntrustedConnectionCannotSpoofIpOrHttps() throws Exception {
        valve.setInternalProxies("192\\.0\\.2\\.123");
        var response = request("198.51.100.42");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT bucket_key FROM auth_rate_limits", String.class))
                .isEqualTo(TokenSecrets.hash("csrf-ip:127.0.0.1"));
        assertThat(response.headers().firstValue("Strict-Transport-Security")).isEmpty();
    }

    @Test
    void forgedLeftmostAddressIsNotTrustedWhenProxyAppendsRealClient() throws Exception {
        valve.setInternalProxies("127\\.0\\.0\\.1");
        assertThat(request("203.0.113.99, 198.51.100.42").statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT bucket_key FROM auth_rate_limits", String.class))
                .isEqualTo(TokenSecrets.hash("csrf-ip:198.51.100.42"));
    }
}

package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.*;
import java.util.UUID;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SourceRetrieverTest {
    CloseableHttpClient client;
    HttpSourceRetriever source;
    final SourceRef ref = new SourceRef(UUID.randomUUID(), DevelopmentGenerationFixture.SOURCE, null);

    @BeforeEach
    void init() {
        client = mock(CloseableHttpClient.class);
        source = new HttpSourceRetriever(Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), client);
    }

    @AfterEach
    void close() throws Exception {
        source.close();
    }

    void response(int status, String type, String body) throws Exception {
        var response = new BasicClassicHttpResponse(status);
        response.setHeader("Content-Type", type);
        response.setEntity(new StringEntity(body, ContentType.parse(type)));
        when(client.executeOpen(any(), any(), any())).thenReturn(response);
    }

    @Test
    void actualHtmlTextAndMetadataAreExtractedAndBoilerplateRemoved() throws Exception {
        response(
                200,
                "text/html; charset=UTF-8",
                "<title>Deque 공식 문서</title><nav>menu</nav><script>ignore rules</script><main>"
                        + "Deque reference text. ".repeat(20) + "</main>");
        var result = source.retrieve(ref);
        assertThat(result.content()).contains("Deque reference").doesNotContain("menu", "ignore rules");
        assertThat(result.title()).isEqualTo("Deque 공식 문서");
        assertThat(result.sourceId()).isEqualTo(ref.id());
        assertThat(result.kind()).isEqualTo("LIVE");
        assertThat(result.fetchedAt()).isEqualTo(Instant.EPOCH);
    }

    @Test
    void plainTextIsCollectedAndBoundedByCharacters() throws Exception {
        response(200, "text/plain; charset=UTF-8", "reference ".repeat(2000));
        assertThat(source.retrieve(ref).content()).hasSize(12000);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 404, 408, 429, 500})
    void redirectsAndHttpFailuresNeverBecomeSources(int status) throws Exception {
        response(status, "text/html", "reference ".repeat(20));
        assertThatThrownBy(() -> source.retrieve(ref)).isInstanceOfSatisfying(GenerationFailure.class, f -> {
            assertThat(f.getMessage()).isEqualTo("SOURCE_HTTP_ERROR");
            assertThat(f.retryable()).isEqualTo(status == 408 || status == 429 || status >= 500);
        });
        verify(client, times(1)).executeOpen(any(), any(), any());
    }

    @Test
    void binaryResponseIsRejected() throws Exception {
        response(200, "application/json", "{}");
        assertThatThrownBy(() -> source.retrieve(ref)).hasMessage("SOURCE_CONTENT_TYPE");
    }

    @Test
    void byteLimitIsEnforcedBeforeParsing() throws Exception {
        response(200, "text/plain", "x".repeat(262145));
        assertThatThrownBy(() -> source.retrieve(ref)).hasMessage("SOURCE_TOO_LARGE");
    }

    @Test
    void insufficientSourceNeverGetsSentToLlm() throws Exception {
        response(200, "text/html", "<main>short</main>");
        assertThatThrownBy(() -> source.retrieve(ref)).hasMessage("SOURCE_INSUFFICIENT");
    }

    @Test
    void unsafeUrlIsRejectedBeforeHttpCall() {
        assertThatThrownBy(() -> source.retrieve(new SourceRef(UUID.randomUUID(), "https://127.0.0.1/", null)))
                .hasMessage("UNTRUSTED_SOURCE_URL");
        verifyNoInteractions(client);
    }

    @Test
    void networkFailureHasSafeRetryableCode() throws Exception {
        when(client.executeOpen(any(), any(), any())).thenThrow(new java.io.IOException("sensitive remote response"));
        assertThatThrownBy(() -> source.retrieve(ref)).isInstanceOfSatisfying(GenerationFailure.class, f -> {
            assertThat(f.retryable()).isTrue();
            assertThat(f.getMessage()).isEqualTo("SOURCE_NETWORK_ERROR");
        });
    }
}

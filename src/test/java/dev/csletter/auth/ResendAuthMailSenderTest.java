package dev.csletter.auth;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.email.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;

class ResendAuthMailSenderTest {
    final LetterMailProvider provider = mock(LetterMailProvider.class);
    final AuthMailStore store = mock(AuthMailStore.class);
    final MailProviderLimits limits = mock(MailProviderLimits.class);
    final ObjectMapper json = new ObjectMapper();
    final UUID id = UUID.randomUUID();
    final Instant now = Instant.parse("2026-11-04T00:00:00Z");
    final String link = "https://csletter.hyungyu.dev/auth/confirm.html#token=unit-test-link";
    ResendAuthMailSender sender;

    @BeforeEach
    void prepare() {
        when(store.begin(eq("member@example.com"), anyString())).thenReturn(Optional.of(id));
        when(limits.awaitReserved("resend", now)).thenReturn(true);
        when(provider.send(anyString(), anyString())).thenReturn(ProviderResult.accepted("message-test"));
        sender = new ResendAuthMailSender(
                provider,
                store,
                limits,
                json,
                Clock.fixed(now, ZoneOffset.UTC),
                "CSLetter <login@csletter.hyungyu.dev>",
                "reply@example.com",
                new AuthEmailRenderer());
    }

    @Test
    void reusesAdapterWithCorrectSenderReplyToAndSeparateIdempotencyKey() throws Exception {
        sender.send("member@example.com", link);
        var payload = ArgumentCaptor.forClass(String.class);
        verify(provider).send(payload.capture(), eq("csletter-auth/" + id));
        var body = json.readTree(payload.getValue());
        assertThat(body.path("from").asText()).isEqualTo("CSLetter <login@csletter.hyungyu.dev>");
        assertThat(body.path("reply_to").asText()).isEqualTo("reply@example.com");
        assertThat(body.path("text").asText()).contains(link);
        var html = org.jsoup.Jsoup.parse(body.path("html").asText());
        assertThat(html.select("a[href]").eachAttr("href")).containsOnly(link);
        assertThat(html.select("script,form")).isEmpty();
        assertThat(html.select("img").eachAttr("src"))
                .containsExactly("https://csletter.hyungyu.dev/brand/logo-lockup@2x.png");
        assertThat(html.selectFirst("h1").text()).contains("이메일로 시작해요");
        assertThat(body.path("tags").get(0).path("name").asText()).isEqualTo("csletter_auth");
        var order = inOrder(store);
        order.verify(store).finish(id, "message-test");
        order.verify(store).event("message-test", id);
    }

    @Test
    void suppressionDoesNotExposeAccountOrCallProvider() {
        when(store.begin(eq("member@example.com"), anyString())).thenReturn(Optional.empty());
        sender.send("member@example.com", link);
        verifyNoInteractions(provider, limits);
    }

    @Test
    void unknownAcceptanceDoesNotRetryOrStoreTokenPayload() {
        when(provider.send(anyString(), anyString()))
                .thenReturn(ProviderResult.failure(ProviderResult.Kind.UNKNOWN, "NETWORK_OR_RESPONSE_ERROR"));
        assertThatThrownBy(() -> sender.send("member@example.com", link))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageNotContaining("unit-test-link");
        verify(provider, times(1)).send(anyString(), anyString());
        verify(store).finish(id, null);
        verify(store, never()).event(anyString(), any());
    }

    @Test
    void sharedProviderRateLimitStopsBeforeHttp() {
        when(limits.awaitReserved("resend", now)).thenReturn(false);
        assertThatThrownBy(() -> sender.send("member@example.com", link)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(provider);
        verify(store).finish(id, null);
    }

    @Test
    void unexpectedAdapterFailureStillFinishesTrackingWithoutLeakingLink() {
        when(provider.send(anyString(), anyString())).thenThrow(new IllegalStateException("fake network"));
        assertThatThrownBy(() -> sender.send("member@example.com", link)).isInstanceOf(IllegalStateException.class);
        verify(store).finish(id, null);
    }
}

package dev.csletter.email;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.auth.AuthProperties;
import dev.csletter.delivery.*;
import java.net.URI;
import java.time.*;
import java.util.*;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.mock.env.MockEnvironment;

class EmailRenderingSecurityTest {
    private static final String KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";

    private EmailProperties properties() {
        return new EmailProperties("disabled", "", "CSLetter <letters@example.com>", KEY, "", 0);
    }

    @Test
    void markdownCannotInjectActiveHtmlOrDangerousUrls() throws Exception {
        var env = new MockEnvironment();
        var clock = Clock.fixed(Instant.parse("2026-10-11T00:00:00Z"), ZoneOffset.UTC);
        var auth = new AuthProperties(URI.create("https://csletter.example.com"), Duration.ofMinutes(10));
        var json = new ObjectMapper();
        var tokens = new UnsubscribeTokens(properties(), env, clock);
        var renderer = new LetterEmailRenderer(json, properties(), auth, tokens, new SafeMarkdown());
        var plan = new DeliveryPlan(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                "<img src=x onerror=alert(1)>",
                "<script>alert(1)</script>\n\n[bad](javascript:alert(1)) [data](data:text/html,test) [relative](/secret) [good](https://example.com/docs)\n\n![tracking](https://example.com/pixel)\n\n```html\n<script>sample</script>\n```",
                DeliveryStatus.PENDING);
        var rendered = json.readTree(renderer.render(plan, "demo@example.com", clock.instant()));
        var html = Jsoup.parse(rendered.path("html").asText());
        assertThat(html.select("script,iframe,form,input")).isEmpty();
        assertThat(html.select("img").eachAttr("src"))
                .containsExactly("https://csletter.hyungyu.dev/brand/logo-lockup@2x.png");
        assertThat(html.selectFirst("h1").text()).isEqualTo(plan.title());
        assertThat(html.select("[onerror],[onclick]")).isEmpty();
        assertThat(html.select("a[href]").eachAttr("href").stream().allMatch(url -> url.startsWith("https://")))
                .isTrue();
        assertThat(html.select("pre code").text()).contains("<script>sample</script>");
    }

    @Test
    void richNewsletterKeepsPlainTextReferencesAndSignedUnsubscribeContract() throws Exception {
        var now = Instant.parse("2026-11-06T00:00:00Z");
        var clock = Clock.fixed(now, ZoneOffset.UTC);
        var auth = new AuthProperties(URI.create("https://csletter.example.com"), Duration.ofMinutes(10));
        var tokens = new UnsubscribeTokens(properties(), new MockEnvironment(), clock);
        var json = new ObjectMapper();
        var renderer = new LetterEmailRenderer(json, properties(), auth, tokens, new SafeMarkdown());
        UUID id = UUID.randomUUID();
        var plan = new DeliveryPlan(
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                "프로세스와 스레드",
                "## 핵심 답변\n\n메모리 공간을 비교해요.\n\n| 구분 | 메모리 |\n| --- | --- |\n| 프로세스 | 독립 |\n| 스레드 | 공유 |\n\n> 공유 자원에 주의하세요.\n\n```java\nThread.startVirtualThread(() -> {});\n```\n\n[공식 자료](https://docs.oracle.com/en/java/)",
                DeliveryStatus.PENDING);
        var payload = json.readTree(renderer.render(plan, "preview@example.test", now));
        var html = Jsoup.parse(payload.path("html").asText());
        assertThat(html.select("h1")).hasSize(1);
        assertThat(html.select("th")).hasSize(2);
        assertThat(html.select("blockquote,pre code")).hasSize(2);
        assertThat(payload.path("text").asText()).contains("프로세스 | 독립", "https://docs.oracle.com/en/java/");
        String stop = html.select("a[href]").eachAttr("href").stream()
                .filter(url -> url.contains("/email/unsubscribe.html#token="))
                .findFirst()
                .orElseThrow();
        String token = stop.substring(stop.indexOf("#token=") + 7);
        assertThat(tokens.verify(token)).isEqualTo(id);
        assertThat(payload.path("headers").path("List-Unsubscribe").asText())
                .isEqualTo("<https://csletter.example.com/api/email/unsubscribe/one-click/" + token + ">");
        assertThat(payload.path("headers").path("List-Unsubscribe-Post").asText())
                .isEqualTo("List-Unsubscribe=One-Click");
        assertThat(payload.path("text").asText()).contains(stop);
    }

    @Test
    void pauseTokensAreBoundToDeliveryPurposeAndExpiry() {
        var clock = Clock.fixed(Instant.parse("2026-10-11T00:00:00Z"), ZoneOffset.UTC);
        var tokens = new UnsubscribeTokens(properties(), new MockEnvironment(), clock);
        UUID id = UUID.randomUUID();
        String token = tokens.issue(id, clock.instant());
        assertThat(tokens.verify(token)).isEqualTo(id);
        assertThatThrownBy(() -> tokens.verify(
                        token.replace(id.toString(), UUID.randomUUID().toString())))
                .isInstanceOf(EmailProblem.class);
        var expired =
                new UnsubscribeTokens(properties(), new MockEnvironment(), Clock.offset(clock, Duration.ofDays(91)));
        assertThatThrownBy(() -> expired.verify(token)).isInstanceOf(EmailProblem.class);
    }

    @Test
    void productionExcludesDevelopmentBeansEvenWhenLocalAndTestAreAlsoEnabled() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("prod", "local", "test");
            context.register(DevelopmentEmailController.class, DevelopmentEmailFixture.class);
            context.refresh();
            assertThat(context.getBeansOfType(DevelopmentEmailController.class)).isEmpty();
            assertThat(context.getBeansOfType(DevelopmentEmailFixture.class)).isEmpty();
        }
    }
}

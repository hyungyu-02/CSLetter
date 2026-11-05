package dev.csletter.email;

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
import static org.assertj.core.api.Assertions.*;

class EmailRenderingSecurityTest {
    private static final String KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    private EmailProperties properties() { return new EmailProperties("disabled", "", "CSLetter <letters@example.com>", KEY, "", 0); }
    @Test void markdownCannotInjectActiveHtmlOrDangerousUrls() throws Exception {
        var env = new MockEnvironment(); var clock = Clock.fixed(Instant.parse("2026-10-11T00:00:00Z"), ZoneOffset.UTC);
        var auth = new AuthProperties(URI.create("https://csletter.example.com"), Duration.ofMinutes(10));
        var json = new ObjectMapper(); var tokens = new UnsubscribeTokens(properties(), env, clock);
        var renderer = new LetterEmailRenderer(json, properties(), auth, tokens);
        var plan = new DeliveryPlan(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, "<img src=x onerror=alert(1)>",
                "<script>alert(1)</script>\n\n[bad](javascript:alert(1)) [data](data:text/html,test) [relative](/secret) [good](https://example.com/docs)\n\n![tracking](https://example.com/pixel)\n\n```html\n<script>sample</script>\n```", DeliveryStatus.PENDING);
        var rendered = json.readTree(renderer.render(plan, "demo@example.com", clock.instant()));
        var html = Jsoup.parse(rendered.path("html").asText());
        assertThat(html.select("script,img,iframe,form,input")).isEmpty();
        assertThat(html.selectFirst("h1").text()).isEqualTo(plan.title());
        assertThat(html.select("[onerror],[onclick]")).isEmpty();
        assertThat(html.select("a[href]").eachAttr("href").stream().allMatch(url -> url.startsWith("https://"))).isTrue();
        assertThat(html.select("pre code").text()).contains("<script>sample</script>");
    }
    @Test void pauseTokensAreBoundToDeliveryPurposeAndExpiry() {
        var clock = Clock.fixed(Instant.parse("2026-10-11T00:00:00Z"), ZoneOffset.UTC);
        var tokens = new UnsubscribeTokens(properties(), new MockEnvironment(), clock);
        UUID id = UUID.randomUUID(); String token = tokens.issue(id, clock.instant());
        assertThat(tokens.verify(token)).isEqualTo(id);
        assertThatThrownBy(() -> tokens.verify(token.replace(id.toString(), UUID.randomUUID().toString())))
                .isInstanceOf(EmailProblem.class);
        var expired = new UnsubscribeTokens(properties(), new MockEnvironment(), Clock.offset(clock, Duration.ofDays(91)));
        assertThatThrownBy(() -> expired.verify(token)).isInstanceOf(EmailProblem.class);
    }
    @Test void productionExcludesDevelopmentBeansEvenWhenLocalAndTestAreAlsoEnabled() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().setActiveProfiles("prod", "local", "test");
            context.register(DevelopmentEmailController.class, DevelopmentEmailFixture.class); context.refresh();
            assertThat(context.getBeansOfType(DevelopmentEmailController.class)).isEmpty();
            assertThat(context.getBeansOfType(DevelopmentEmailFixture.class)).isEmpty();
        }
    }
}

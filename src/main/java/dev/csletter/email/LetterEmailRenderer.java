package dev.csletter.email;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.csletter.auth.AuthProperties;
import dev.csletter.delivery.DeliveryPlan;
import java.time.Instant;
import java.util.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Entities;
import org.springframework.stereotype.Component;

@Component
public class LetterEmailRenderer {
    @org.springframework.beans.factory.annotation.Value("${csletter.email.reply-to:}")
    private String replyTo = "";

    private final ObjectMapper json;
    private final EmailProperties properties;
    private final AuthProperties auth;
    private final UnsubscribeTokens tokens;
    private final String template;
    private final EmailLayout layout = new EmailLayout();
    private final SafeMarkdown markdown;

    public LetterEmailRenderer(
            ObjectMapper json,
            EmailProperties properties,
            AuthProperties auth,
            UnsubscribeTokens tokens,
            SafeMarkdown markdown)
            throws Exception {
        this.json = json;
        this.properties = properties;
        this.auth = auth;
        this.tokens = tokens;
        this.markdown = markdown;
        template = EmailLayout.read("email/letter.html");
    }

    public String render(DeliveryPlan plan, String recipient, Instant now) {
        try {
            if (properties.from().contains("\r") || properties.from().contains("\n"))
                throw new IllegalArgumentException("Invalid sender");
            new jakarta.mail.internet.InternetAddress(properties.from(), true).validate();
            String title = plan.title().replaceAll("[\\r\\n\\x00]", " ");
            String clean = markdown.toHtml(plan.contentMarkdown());
            var body = Jsoup.parseBodyFragment(clean).body();
            body.select("h1,h2,h3,h4")
                    .attr(
                            "style",
                            "font-size:20px;line-height:1.5;margin:24px 0 12px;color:#202332;letter-spacing:-0.5px;");
            body.select("p,ul,ol").attr("style", "margin:0 0 16px;");
            body.select("a").attr("style", "color:#5754df;text-decoration:underline;overflow-wrap:anywhere;");
            body.select("pre")
                    .attr(
                            "style",
                            "background:#f7f8fb;color:#454b5a;padding:18px;border:1px solid #e9eaf0;border-radius:12px;font-size:13px;line-height:1.6;white-space:pre-wrap;word-break:break-word;");
            body.select("code")
                    .attr(
                            "style",
                            "font-family:Consolas,monospace;font-size:13px;overflow-wrap:anywhere;background:#eeedff;color:#4541a7;padding:2px 4px;border-radius:4px;");
            body.select("table")
                    .attr("width", "100%")
                    .attr(
                            "style",
                            "width:100%;border-collapse:collapse;font-size:14px;table-layout:fixed;margin:16px 0;");
            body.select("th,td")
                    .attr("style", "border:1px solid #e9eaf0;padding:12px;text-align:left;word-break:break-word;");
            body.select("pre code")
                    .attr(
                            "style",
                            "font-family:Consolas,monospace;font-size:13px;overflow-wrap:anywhere;color:inherit;background:transparent;padding:0;");
            body.select("th")
                    .attr(
                            "style",
                            "border:1px solid #e9eaf0;padding:12px;text-align:left;word-break:break-word;background:#eeedff;color:#4541a7;");
            body.select("blockquote")
                    .attr(
                            "style",
                            "margin:20px 0;padding:16px 20px;background:#f7f8fb;border-left:3px solid #5754df;color:#626877;");
            body.select("hr").attr("style", "border:0;border-top:1px solid #e9eaf0;margin:28px 0;");
            String token = tokens.issue(plan.deliveryId(), now);
            String base = auth.baseUrl().toString().replaceAll("/$", "");
            String manage = base + "/subscription/index.html";
            String archive = base + "/archive/index.html";
            String stop = base + "/email/unsubscribe.html#token=" + token;
            String oneClick = base + "/api/email/unsubscribe/one-click/" + token;
            var plain = body.clone();
            plain.select("a[href]").forEach(a -> a.appendText(" (" + a.attr("href") + ")"));
            plain.select("table").forEach(table -> {
                String rows = table.select("tr").stream()
                        .map(row -> row.children().stream()
                                .map(org.jsoup.nodes.Element::text)
                                .collect(java.util.stream.Collectors.joining(" | ")))
                        .collect(java.util.stream.Collectors.joining("\n"));
                table.replaceWith(new org.jsoup.nodes.TextNode("\n\n" + rows + "\n\n"));
            });
            plain.select("p,h1,h2,h3,h4,li,pre,tr,blockquote,br").after(new org.jsoup.nodes.TextNode("\n\n"));
            var payload = new LinkedHashMap<String, Object>();
            payload.put("from", properties.from());
            payload.put("to", List.of(recipient));
            payload.put("subject", "[CSLetter] " + title);
            payload.put(
                    "html",
                    layout.wrap(
                            "오늘의 CS 질문과 해설이 도착했어요. 하나씩, 나의 속도로 쌓아 보세요.",
                            template.formatted(
                                    Entities.escape(title),
                                    body.html(),
                                    Entities.escape(manage),
                                    Entities.escape(stop),
                                    Entities.escape(archive))));
            payload.put(
                    "text",
                    "CSLetter — " + title + "\n\n"
                            + plain.wholeText().replaceAll("\n{3,}", "\n\n").strip() + "\n\n지난 레터 다시 보기: " + archive
                            + "\n구독 설정: " + manage + "\n구독 일시정지: " + stop);
            if (!replyTo.isBlank()) payload.put("reply_to", replyTo);
            payload.put(
                    "headers",
                    Map.of(
                            "List-Unsubscribe",
                            "<" + oneClick + ">",
                            "List-Unsubscribe-Post",
                            "List-Unsubscribe=One-Click"));
            payload.put(
                    "tags",
                    List.of(Map.of(
                            "name",
                            "csletter_delivery",
                            "value",
                            plan.deliveryId().toString())));
            return json.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new IllegalArgumentException("Letter email cannot be rendered");
        }
    }
}

package dev.csletter.email;

import java.util.List;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.safety.Safelist;
import org.springframework.stereotype.Component;

/** 레터 Markdown을 허용 목록 기반 HTML로 바꿉니다. 이메일과 웹 아카이브가 같은 규칙을 씁니다. */
@Component
public class SafeMarkdown {
    public static final int MAX_LENGTH = 200_000;
    private final Parser markdown;
    private final HtmlRenderer html;
    private final Safelist allowed = Safelist.none()
            .addTags(
                    "p",
                    "a",
                    "strong",
                    "em",
                    "code",
                    "pre",
                    "ul",
                    "ol",
                    "li",
                    "blockquote",
                    "h1",
                    "h2",
                    "h3",
                    "h4",
                    "hr",
                    "br",
                    "table",
                    "thead",
                    "tbody",
                    "tr",
                    "th",
                    "td")
            .addAttributes("a", "href", "title")
            .addProtocols("a", "href", "https");

    public SafeMarkdown() {
        var extensions = List.of(TablesExtension.builder().maxCells(10000).build());
        markdown = Parser.builder()
                .extensions(extensions)
                .postProcessor(new KoreanBold())
                .build();
        html = HtmlRenderer.builder()
                .extensions(extensions)
                .escapeHtml(true)
                .sanitizeUrls(true)
                .build();
    }

    public String toHtml(String content) {
        if (content.length() > MAX_LENGTH) throw new IllegalArgumentException("Letter too large");
        return Jsoup.clean(
                html.render(markdown.parse(content)), "", allowed, new Document.OutputSettings().prettyPrint(false));
    }
}

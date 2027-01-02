package dev.csletter.email;

import static org.assertj.core.api.Assertions.assertThat;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SafeMarkdownTest {
    private final SafeMarkdown markdown = new SafeMarkdown();

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "**열린 파일 설명(open file description)**을 공유합니다. | <p><strong>열린 파일 설명(open file description)</strong>을 공유합니다.</p>",
                "**“스택”**과 **큐(Queue)**의 차이 | <p><strong>“스택”</strong>과 <strong>큐(Queue)</strong>의 차이</p>",
                "**`fork()`**는 **평범한 굵기**입니다. | <p><strong><code>fork()</code></strong>는 <strong>평범한 굵기</strong>입니다.</p>",
                "- **힙(heap)**에 저장 | <li><strong>힙(heap)</strong>에 저장</li>",
            })
    void boldBeforeKoreanParticleIsRendered(String source, String expected) {
        assertThat(markdown.toHtml(source)).contains(expected);
    }

    @Test
    void boldInTableCellIsRendered() {
        var html = Jsoup.parse(markdown.toHtml("| 구분 |\n|---|\n| **공유(shared)**됨 |"));
        assertThat(html.select("td strong").text()).isEqualTo("공유(shared)");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "`a**(b)**가` | <p><code>a**(b)**가</code></p>",
                "2 ** 3 ** 2 | <p>2 ** 3 ** 2</p>",
                "**닫히지 않음(open)은 그대로 | <p>**닫히지 않음(open)은 그대로</p>",
            })
    void codeAndUnpairedMarksAreKept(String source, String expected) {
        assertThat(markdown.toHtml(source).strip()).isEqualTo(expected);
    }

    @Test
    void repairedBoldStillEscapesHtml() {
        assertThat(markdown.toHtml("**<script>alert(1)</script>(x)**은"))
                .doesNotContain("<script")
                .contains("<strong>");
    }
}

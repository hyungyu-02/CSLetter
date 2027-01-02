package dev.csletter.notify;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class DiscordLetterMessagesTest {
    final ObjectMapper json = new ObjectMapper();

    GeneratedLetter letter(String title, String markdown) {
        return new GeneratedLetter(22000, "Java·JVM", title, markdown, 1, 2, Instant.parse("2026-12-07T17:03:00Z"));
    }

    @Test
    void shortLetterIsOneMessageWithMetadataAndNoMentions() {
        var messages = DiscordLetterMessages.build(letter("Deque란?", "## 핵심 답변\n@everyone 본문"), json);
        assertThat(messages).hasSize(1);
        var message = messages.getFirst();
        assertThat(message.path("allowed_mentions").path("parse").isArray()).isTrue();
        assertThat(message.path("allowed_mentions").path("parse")).isEmpty();
        var embed = message.path("embeds").get(0);
        assertThat(embed.path("title").asText()).isEqualTo("📬 Deque란?");
        assertThat(embed.path("description").asText()).isEqualTo("## 핵심 답변\n@everyone 본문");
        assertThat(embed.path("fields").get(0).path("value").asText()).isEqualTo("#22");
        assertThat(embed.path("fields").get(2).path("value").asText()).isEqualTo("사이클 1 · 시도 2");
        assertThat(embed.path("footer").path("text").asText()).isEqualTo("CSLetter 레터 생성 · 1/1 · 2026-12-08 02:03 KST");
    }

    @Test
    void maximumLengthLetterIsSplitWithinDiscordLimitsAndKeepsAllText() {
        var body = new StringBuilder();
        int paragraph = 0;
        while (body.length() < 11800)
            body.append("문단 ")
                    .append(paragraph++)
                    .append(" ")
                    .append(String.join(" ", java.util.Collections.nCopies(20, "가나다라마바사")))
                    .append("\n\n");
        String markdown = body.toString().strip();
        var messages = DiscordLetterMessages.build(letter("긴 레터", markdown), json);
        assertThat(messages.size()).isBetween(3, 5);
        var joined = new StringBuilder();
        for (int i = 0; i < messages.size(); i++) {
            var embed = messages.get(i).path("embeds").get(0);
            String description = embed.path("description").asText();
            assertThat(description.length()).isLessThanOrEqualTo(4096);
            assertThat(json.valueToTree(embed).toString().length()).isLessThan(6000);
            assertThat(embed.path("footer").path("text").asText()).contains((i + 1) + "/" + messages.size());
            assertThat(embed.has("title")).isEqualTo(i == 0);
            joined.append(description).append("\n\n");
        }
        assertThat(joined.toString().strip()).isEqualTo(markdown);
    }

    @Test
    void codeBlockSplitAcrossMessagesIsClosedAndReopened() {
        String code = "```java\n" + "int value = 1; // 설명\n".repeat(400) + "```";
        String markdown = "## 예시\n\n" + code + "\n\n끝 문단";
        var chunks = DiscordLetterMessages.split(markdown, DiscordLetterMessages.CHUNK_LIMIT);
        assertThat(chunks.size()).isGreaterThan(1);
        for (String chunk : chunks) {
            assertThat(chunk.length()).isLessThanOrEqualTo(DiscordLetterMessages.CHUNK_LIMIT);
            long fences =
                    chunk.lines().filter(line -> line.strip().startsWith("```")).count();
            assertThat(fences % 2).as("balanced fences in chunk").isZero();
        }
        assertThat(chunks.get(1)).startsWith("```java\n");
        assertThat(chunks.getLast()).endsWith("끝 문단");
    }

    @Test
    void overlongSingleLineIsHardWrapped() {
        var chunks = DiscordLetterMessages.split("x".repeat(9000), 3900);
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.length()).isLessThanOrEqualTo(3900));
        assertThat(String.join("", chunks)).isEqualTo("x".repeat(9000));
    }

    @Test
    void longTitleIsTruncatedToDiscordLimit() {
        var embed = DiscordLetterMessages.build(letter("가".repeat(600), "본문"), json)
                .getFirst()
                .path("embeds")
                .get(0);
        assertThat(embed.path("title").asText().length()).isEqualTo(256);
        assertThat(embed.path("title").asText()).endsWith("…");
    }

    @Test
    void webhookUrlMustBeDiscordHttpsAndIsNotPrinted() {
        assertThat(new NotifyProperties("").discordEnabled()).isFalse();
        var configured = new NotifyProperties("https://discord.com/api/webhooks/123/secret-token");
        assertThat(configured.discordEnabled()).isTrue();
        assertThat(configured.toString()).doesNotContain("secret-token");
        assertThatThrownBy(() -> new NotifyProperties("http://discord.com/api/webhooks/1/x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new NotifyProperties("https://example.com/api/webhooks/1/x"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

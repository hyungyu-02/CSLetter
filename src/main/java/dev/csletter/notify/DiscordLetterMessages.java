package dev.csletter.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 레터 하나를 Discord 웹훅 메시지 목록으로 바꿉니다.
 *
 * <p>Discord 임베드 설명은 4096자, 메시지 하나의 임베드 합계는 6000자까지라 본문(최대 12000자)을
 * {@link #CHUNK_LIMIT}자 이하로 나눠 메시지마다 임베드 하나씩 보냅니다. 코드 블록 중간에서 나뉘면
 * 앞 조각은 블록을 닫고 다음 조각은 같은 여는 줄로 다시 엽니다.
 * LLM이 쓴 본문에 @everyone 같은 멘션이 있어도 아무도 호출하지 않도록 allowed_mentions를 비웁니다.
 */
public final class DiscordLetterMessages {
    static final int CHUNK_LIMIT = 3900;
    static final int TITLE_LIMIT = 256;
    static final int COLOR = 0x5754DF;
    private static final DateTimeFormatter KST =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'KST'").withZone(ZoneId.of("Asia/Seoul"));

    private DiscordLetterMessages() {}

    public static List<ObjectNode> build(GeneratedLetter letter, ObjectMapper json) {
        var chunks = split(letter.markdown(), CHUNK_LIMIT);
        var messages = new ArrayList<ObjectNode>();
        for (int i = 0; i < chunks.size(); i++) {
            var message = json.createObjectNode();
            message.putObject("allowed_mentions").putArray("parse");
            var embed = message.putArray("embeds").addObject();
            embed.put("color", COLOR);
            if (i == 0) {
                embed.put("title", truncate("📬 " + letter.title(), TITLE_LIMIT));
                var fields = embed.putArray("fields");
                field(fields.addObject(), "토픽", "#" + topicNumber(letter.sortOrder()));
                field(fields.addObject(), "카테고리", truncate(letter.category(), 1024));
                field(fields.addObject(), "생성 시도", "사이클 " + letter.cycle() + " · 시도 " + letter.attempt());
                field(fields.addObject(), "본문", letter.markdown().length() + "자");
            }
            embed.put("description", chunks.get(i));
            embed.putObject("footer")
                    .put(
                            "text",
                            "CSLetter 레터 생성 · " + (i + 1) + "/" + chunks.size()
                                    + (letter.publishedAt() == null ? "" : " · " + KST.format(letter.publishedAt())));
            messages.add(message);
        }
        return messages;
    }

    /** sort_order는 1000 단위로 매겨지므로 대시보드와 같이 1000으로 나눈 값을 토픽 번호로 씁니다. */
    static String topicNumber(long sortOrder) {
        return sortOrder % 1000 == 0 ? Long.toString(sortOrder / 1000) : Long.toString(sortOrder);
    }

    static List<String> split(String markdown, int limit) {
        var chunks = new ArrayList<String>();
        var current = new StringBuilder();
        String fenceOpen = null;
        for (String line : markdown.replace("\r\n", "\n").split("\n", -1)) {
            for (String piece : hardWrap(line, limit - 16)) {
                int closing = fenceOpen == null ? 0 : 4;
                if (current.length() + piece.length() + 1 + closing > limit && !current.isEmpty()) {
                    String carry = "";
                    if (fenceOpen == null) {
                        // 코드 블록 밖이면 가능한 한 문단 경계(빈 줄)에서 끊습니다.
                        int paragraph = current.lastIndexOf("\n\n");
                        if (paragraph > limit / 2 && insideFenceAt(current, paragraph) == null) {
                            carry = current.substring(paragraph + 2);
                            current.setLength(paragraph);
                        }
                    } else {
                        current.append("```");
                    }
                    add(chunks, current);
                    current = new StringBuilder();
                    if (fenceOpen != null) current.append(fenceOpen).append('\n');
                    current.append(carry);
                    if (!carry.isEmpty() && current.length() + piece.length() + 1 > limit) {
                        add(chunks, current);
                        current = new StringBuilder();
                    }
                }
                current.append(piece).append('\n');
            }
            fenceOpen = nextFence(fenceOpen, line);
        }
        add(chunks, current);
        if (chunks.isEmpty()) chunks.add("(본문 없음)");
        return chunks;
    }

    private static void add(List<String> chunks, StringBuilder text) {
        String value = text.toString().strip();
        if (!value.isEmpty()) chunks.add(value);
    }

    /** 이 위치까지 읽었을 때 열려 있는 코드 블록의 여는 줄(없으면 null). */
    private static String insideFenceAt(CharSequence text, int end) {
        String open = null;
        for (String line : text.subSequence(0, end).toString().split("\n", -1)) open = nextFence(open, line);
        return open;
    }

    private static String nextFence(String open, String line) {
        String stripped = line.strip();
        if (open == null) {
            return stripped.startsWith("```") || stripped.startsWith("~~~") ? stripped : null;
        }
        char marker = open.charAt(0);
        int openLength = run(open, marker);
        int length = run(stripped, marker);
        return length >= openLength && stripped.substring(length).isBlank() ? null : open;
    }

    private static int run(String text, char marker) {
        int length = 0;
        while (length < text.length() && text.charAt(length) == marker) length++;
        return length;
    }

    private static List<String> hardWrap(String line, int size) {
        if (line.length() <= size) return List.of(line);
        var pieces = new ArrayList<String>();
        for (int start = 0; start < line.length(); start += size)
            pieces.add(line.substring(start, Math.min(line.length(), start + size)));
        return pieces;
    }

    private static void field(ObjectNode field, String name, String value) {
        field.put("name", name).put("value", value.isBlank() ? "-" : value).put("inline", true);
    }

    private static String truncate(String value, int limit) {
        if (value == null) return "";
        return value.length() <= limit ? value : value.substring(0, limit - 1) + "…";
    }
}

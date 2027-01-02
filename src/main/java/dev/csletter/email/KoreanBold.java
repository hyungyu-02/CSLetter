package dev.csletter.email;

import java.util.ArrayList;
import java.util.List;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Node;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.parser.PostProcessor;

/**
 * CommonMark는 {@code **설명(description)**을}처럼 문장부호로 끝난 굵은 글씨 바로 뒤에 조사가 붙으면
 * 닫는 기호로 인정하지 않아 {@code **}를 글자로 남깁니다. 한국어에서는 흔한 표기라 파싱 뒤에 짝을 찾아 굵게 바꿉니다.
 *
 * <p>코드는 별도 노드라 건드리지 않고, 짝이 없거나 안쪽이 공백과 맞닿은 {@code **}는 그대로 둡니다.
 */
final class KoreanBold implements PostProcessor {
    private static final String MARK = "**";

    @Override
    public Node process(Node node) {
        fix(node);
        return node;
    }

    private void fix(Node parent) {
        var marks = new ArrayList<Text>();
        for (Node child : children(parent)) {
            if (child instanceof Text text) marks.addAll(split(text));
            else fix(child);
        }
        Text open = null;
        for (Text mark : marks) {
            if (open != null && touches(mark.getPrevious(), true)) {
                wrap(open, mark);
                open = null;
            } else if (touches(mark.getNext(), false)) open = mark;
        }
    }

    /** 글자로 남은 {@code **}만 따로 떼어 냅니다. 별표가 셋 이상 이어진 곳은 뜻이 모호해 제외합니다. */
    private List<Text> split(Text text) {
        var marks = new ArrayList<Text>();
        String[] parts = text.getLiteral().split("(?<!\\*)\\*\\*(?!\\*)", -1);
        if (parts.length == 1) return marks;
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                var mark = new Text(MARK);
                text.insertBefore(mark);
                marks.add(mark);
            }
            if (!parts[i].isEmpty()) text.insertBefore(new Text(parts[i]));
        }
        text.unlink();
        return marks;
    }

    /** 기호 안쪽이 공백이나 줄바꿈이 아닌 내용과 바로 붙어 있는지 봅니다. */
    private boolean touches(Node inner, boolean atEnd) {
        if (inner == null || inner instanceof SoftLineBreak || inner instanceof HardLineBreak) return false;
        if (!(inner instanceof Text text)) return true;
        String value = text.getLiteral();
        return !value.isEmpty() && !Character.isWhitespace(value.charAt(atEnd ? value.length() - 1 : 0));
    }

    private void wrap(Text open, Text close) {
        var strong = new StrongEmphasis(MARK);
        while (open.getNext() != close) strong.appendChild(open.getNext());
        open.insertAfter(strong);
        open.unlink();
        close.unlink();
    }

    private List<Node> children(Node parent) {
        var result = new ArrayList<Node>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNext()) result.add(child);
        return result;
    }
}

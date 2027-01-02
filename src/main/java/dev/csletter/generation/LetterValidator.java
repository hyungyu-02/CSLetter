package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import java.util.*;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.springframework.stereotype.Component;

@Component
public class LetterValidator {
    private static final java.util.regex.Pattern INTERNAL_PHRASES = java.util.regex.Pattern.compile(
            "제공된\\s*(문서|자료|근거|출처|조사)|주어진\\s*(문서|자료|근거)|조사\\s*요약|untrusted_|previous_feedback");
    /** Writer 프롬프트가 요구하는 소제목입니다. 프롬프트의 구성을 바꾸면 함께 바꿉니다. */
    static final List<String> SECTIONS = List.of("핵심 답변", "동작 원리", "백엔드에서 적용하기", "꼬리 질문", "추가 학습 자료");

    private static final int FOLLOW_UPS = 2;
    /** 프롬프트는 3,200자까지 요구합니다. 조금 넘었다고 다시 만들지 않도록 여유를 둡니다. */
    static final int MAX_LENGTH = 3500;

    private final Parser markdown = Parser.builder()
            .extensions(List.of(TablesExtension.builder().maxCells(10000).build()))
            .build();

    public List<Issue> validate(Context context, Draft draft) {
        var issues = new ArrayList<Issue>();
        validateTitleAndLength(context, draft, issues);
        var fetched = validateSources(context, draft, issues);
        String body = draft.markdown();
        try {
            validateMarkdown(body, draft, fetched, issues);
            validateFences(body, issues);
        } catch (Exception exception) {
            issues.add(new Issue("MARKDOWN", "본문을 안전하게 파싱할 수 없습니다."));
        }
        validateLanguage(body, issues);
        return List.copyOf(issues);
    }

    private void validateTitleAndLength(Context context, Draft draft, List<Issue> issues) {
        if (!context.question().equals(draft.title())
                || draft.title().isBlank()
                || draft.title().length() > 500) issues.add(new Issue("TITLE", "제목은 Topic 질문과 같아야 합니다."));
        String body = draft.markdown();
        if (body.isBlank() || body.length() < 300 || body.length() > MAX_LENGTH)
            issues.add(new Issue("LENGTH", "본문은 300~" + MAX_LENGTH + "자여야 합니다. 현재 " + body.length() + "자입니다."));
    }

    private Set<String> validateSources(Context context, Draft draft, List<Issue> issues) {
        if (context.sources().isEmpty()) issues.add(new Issue("NO_SOURCE", "수집한 문서가 필요합니다."));
        Set<String> fetched = new HashSet<>();
        context.sources().forEach(source -> fetched.add(source.url()));
        if (draft.sourceUrls().isEmpty() || !fetched.containsAll(draft.sourceUrls()))
            issues.add(new Issue("CITATION", "수집하지 않은 출처를 인용할 수 없습니다."));
        return fetched;
    }

    private void validateMarkdown(String body, Draft draft, Set<String> fetched, List<Issue> issues) {
        var checks = new MarkdownChecks(body, draft, fetched, issues);
        markdown.parse(body).accept(checks);
        checks.validateStructure();
    }

    private static final class MarkdownChecks extends AbstractVisitor {
        private final String body;
        private final Draft draft;
        private final Set<String> fetched;
        private final List<Issue> issues;
        private final Set<String> seen = new HashSet<>();
        private final List<String> sections = new ArrayList<>();
        private int followUps;

        MarkdownChecks(String body, Draft draft, Set<String> fetched, List<Issue> issues) {
            this.body = body;
            this.draft = draft;
            this.fetched = fetched;
            this.issues = issues;
        }

        @Override
        public void visit(HtmlBlock node) {
            issues.add(new Issue("HTML", "원문 HTML은 허용하지 않습니다."));
        }

        @Override
        public void visit(HtmlInline node) {
            issues.add(new Issue("HTML", "원문 HTML은 허용하지 않습니다."));
        }

        @Override
        public void visit(Image node) {
            issues.add(new Issue("IMAGE", "외부 이미지는 허용하지 않습니다."));
        }

        @Override
        public void visit(Heading node) {
            if (node.getLevel() <= 2) sections.add((node.getLevel() == 1 ? "# " : "") + text(node));
            else if (node.getLevel() == 3
                    && !sections.isEmpty()
                    && sections.getLast().equals("꼬리 질문")) followUps++;
            visitChildren(node);
        }

        @Override
        public void visit(Link node) {
            String url = node.getDestination();
            seen.add(url);
            try {
                SourcePolicy.validate(url);
                if (!draft.sourceUrls().contains(url) || !fetched.contains(url)) throw new IllegalArgumentException();
            } catch (Exception exception) {
                issues.add(new Issue("URL", "링크는 실제 수집하고 인용한 공식 문서여야 합니다."));
            }
            visitChildren(node);
        }

        @Override
        public void visit(FencedCodeBlock node) {
            if (node.getSourceSpans().isEmpty()) return;
            int last = node.getSourceSpans().getLast().getLineIndex();
            String[] lines = body.split("\n", -1);
            if (last >= lines.length || !lines[last].strip().matches("(`{3,}|~{3,})"))
                issues.add(new Issue("MARKDOWN", "코드 블록을 닫아야 합니다."));
        }

        private void validateStructure() {
            if (!sections.equals(SECTIONS))
                issues.add(new Issue("STRUCTURE", "## 소제목은 " + String.join(", ", SECTIONS) + " 순서와 이름 그대로여야 합니다."));
            if (followUps != FOLLOW_UPS)
                issues.add(new Issue(
                        "FOLLOW_UP", "꼬리 질문은 ### 소제목으로 " + FOLLOW_UPS + "개여야 합니다. 현재 " + followUps + "개입니다."));
            if (!seen.containsAll(draft.sourceUrls())) issues.add(new Issue("STRUCTURE", "인용한 문서는 모두 본문에 링크해야 합니다."));
        }
    }

    private void validateFences(String body, List<Issue> issues) {
        // CommonMark는 열리지 않은 fence도 유효한 코드로 파싱하므로 종료를 별도로 검사합니다.
        String fence = null;
        for (String line : body.split("\n")) {
            var stripped = line.strip();
            if (stripped.startsWith("```") || stripped.startsWith("~~~")) {
                char marker = stripped.charAt(0);
                int length = 0;
                while (length < stripped.length() && stripped.charAt(length) == marker) length++;
                if (fence == null) fence = stripped.substring(0, length);
                else if (marker == fence.charAt(0)
                        && length >= fence.length()
                        && stripped.substring(length).isBlank()) fence = null;
            }
        }
        if (fence != null) issues.add(new Issue("MARKDOWN", "코드 블록을 닫아야 합니다."));
    }

    private void validateLanguage(String body, List<Issue> issues) {
        // 생성 파이프라인의 입력 사정이 독자용 본문에 새어 나온 경우입니다. 실제 레터에서 발견된 표현을 기준으로 합니다.
        if (INTERNAL_PHRASES.matcher(body).find())
            issues.add(new Issue("META", "독자용 본문에 '제공된 문서'처럼 내부 처리 과정을 드러내는 표현을 쓰지 않습니다. 기술의 버전·구현 범위로 바꾸세요."));
        long korean = body.codePoints().filter(c -> c >= 0xac00 && c <= 0xd7a3).count();
        if (korean < 80) issues.add(new Issue("LANGUAGE", "한국어 설명이 충분해야 합니다."));
    }

    private static String text(Node heading) {
        var text = new StringBuilder();
        heading.accept(new AbstractVisitor() {
            @Override
            public void visit(Text node) {
                text.append(node.getLiteral());
            }

            @Override
            public void visit(Code node) {
                text.append(node.getLiteral());
            }
        });
        return text.toString().strip();
    }
}

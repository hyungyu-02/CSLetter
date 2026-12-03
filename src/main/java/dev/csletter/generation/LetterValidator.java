package dev.csletter.generation;

import java.util.*;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.springframework.stereotype.Component;
import static dev.csletter.generation.GenerationData.*;

@Component
public class LetterValidator {
    private static final java.util.regex.Pattern INTERNAL_PHRASES = java.util.regex.Pattern.compile(
            "제공된\\s*(문서|자료|근거|출처|조사)|주어진\\s*(문서|자료|근거)|조사\\s*요약|untrusted_|previous_feedback");
    private final Parser markdown =Parser.builder().extensions(List.of(TablesExtension.builder().maxCells(10000).build())).build();
    public List<Issue> validate(Context context, Draft draft) {
        var issues = new ArrayList<Issue>();
        if (!context.question().equals(draft.title()) || draft.title().isBlank() || draft.title().length() > 500) issues.add(new Issue("TITLE", "제목은 Topic 질문과 같아야 합니다."));
        String body = draft.markdown();
        if (body.isBlank() || body.length() < 300 || body.length() > 12000) issues.add(new Issue("LENGTH", "본문은 300~12000자여야 합니다."));
        if (context.sources().isEmpty()) issues.add(new Issue("NO_SOURCE", "수집한 문서가 필요합니다."));
        Set<String> fetched = new HashSet<>(); context.sources().forEach(source -> fetched.add(source.url()));
        if (draft.sourceUrls().isEmpty() || !fetched.containsAll(draft.sourceUrls())) issues.add(new Issue("CITATION", "수집하지 않은 출처를 인용할 수 없습니다."));
        try {
            var seen = new HashSet<String>(); int[] headings = {0};
            markdown.parse(body).accept(new AbstractVisitor() {
                @Override public void visit(HtmlBlock node) { issues.add(new Issue("HTML", "원문 HTML은 허용하지 않습니다.")); }
                @Override public void visit(HtmlInline node) { issues.add(new Issue("HTML", "원문 HTML은 허용하지 않습니다.")); }
                @Override public void visit(Image node) { issues.add(new Issue("IMAGE", "외부 이미지는 허용하지 않습니다.")); }
                @Override public void visit(Heading node) { headings[0]++; visitChildren(node); }
                @Override public void visit(Link node) {
                    String url = node.getDestination(); seen.add(url);
                    try { SourcePolicy.validate(url); if (!draft.sourceUrls().contains(url) || !fetched.contains(url)) throw new IllegalArgumentException(); }
                    catch (Exception exception) { issues.add(new Issue("URL", "링크는 실제 수집하고 인용한 공식 문서여야 합니다.")); }
                    visitChildren(node);
                }
                @Override public void visit(FencedCodeBlock node) {
                    if (node.getSourceSpans().isEmpty()) return;
                    int last = node.getSourceSpans().getLast().getLineIndex();
                    String[] lines = body.split("\n", -1);
                    if (last >= lines.length || !lines[last].strip().matches("(`{3,}|~{3,})")) issues.add(new Issue("MARKDOWN", "코드 블록을 닫아야 합니다."));
                }
            });
            if (headings[0] < 2 || !seen.containsAll(draft.sourceUrls())) issues.add(new Issue("STRUCTURE", "소제목과 인용 문서 링크가 필요합니다."));
            // CommonMark는 열리지 않은 fence도 유효한 코드로 파싱하므로 종료를 별도로 검사합니다.
            String fence = null;
            for (String line : body.split("\n")) {
                var stripped = line.strip();
                if (stripped.startsWith("```") || stripped.startsWith("~~~")) {
                    char marker = stripped.charAt(0); int length = 0; while (length < stripped.length() && stripped.charAt(length) == marker) length++;
                    if (fence == null) fence = stripped.substring(0,length);
                    else if (marker == fence.charAt(0) && length >= fence.length() && stripped.substring(length).isBlank()) fence = null;
                }
            }
            if (fence != null) issues.add(new Issue("MARKDOWN", "코드 블록을 닫아야 합니다."));
        } catch (Exception exception) { issues.add(new Issue("MARKDOWN", "본문을 안전하게 파싱할 수 없습니다.")); }
        // 생성 파이프라인의 입력 사정이 독자용 본문에 새어 나온 경우입니다. 실제 레터에서 발견된 표현을 기준으로 합니다.
        if (INTERNAL_PHRASES.matcher(body).find()) issues.add(new Issue("META", "독자용 본문에 '제공된 문서'처럼 내부 처리 과정을 드러내는 표현을 쓰지 않습니다. 기술의 버전·구현 범위로 바꾸세요."));
        long korean = body.codePoints().filter(c -> c >= 0xac00 && c <= 0xd7a3).count();
        if (korean < 80) issues.add(new Issue("LANGUAGE", "한국어 설명이 충분해야 합니다."));
        return List.copyOf(issues);
    }
}

package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

/** 웹 검색은 별도 호출입니다. 원문 수집 기록과 AI가 작성한 조사 요약을 혼동하지 않습니다. */
@Service
public class WebResearch {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(WebResearch.class);
    /** 문서 내용을 바꾸지 않는 추적용 쿼리(검색·SNS 유입 표시). 2026-12-17에 LinkedIn의 trk가 붙은 공식 문서 인용이 거절됐습니다. */
    static final java.util.regex.Pattern TRACKING_PARAM = java.util.regex.Pattern.compile(
            "(utm_[a-z_]+|trk|trkInfo|gclid|fbclid|msclkid|mc_cid|mc_eid|_hsenc|_hsmi|ref_src)=[^&]*");

    private final ResearchProperties settings;
    private final GenerationProperties generation;
    private final LlmProvider provider;
    private final GenerationStore store;
    private final ObjectMapper json;
    private final Clock clock;

    public WebResearch(
            ResearchProperties settings,
            GenerationProperties generation,
            LlmProvider provider,
            GenerationStore store,
            ObjectMapper json,
            Clock clock) {
        this.settings = settings;
        this.generation = generation;
        this.provider = provider;
        this.store = store;
        this.json = json;
        this.clock = clock;
    }

    public boolean enabled() {
        return settings.enabled(provider);
    }

    public Context collect(Claim claim) {
        for (var ref : claim.refs()) {
            SourcePolicy.validate(ref.url());
            if (ref.fixtureKey() != null) throw new GenerationFailure("FIXTURE_NOT_ALLOWED_FOR_LIVE_GENERATION", false);
        }
        var request = request(claim).forAttempt(claim.attemptId());
        store.callStarted(claim, request);
        var response = provider.complete(request);
        store.callReceived(claim, "RESEARCHER", response);
        var research = new Research(response.text(), response.webEvidence());
        // 불완전한 응답도 실패 원인·사용량과 함께 보존하되 작성 단계로 넘기지 않습니다.
        store.research(claim, research);
        return context(claim, response, clock);
    }

    LlmProvider.Request request(Claim claim) {
        try (var input = new ClassPathResource("generation/prompts/researcher-v3.txt").getInputStream()) {
            return new LlmProvider.Request(
                    "RESEARCHER",
                    settings.model().isBlank() ? generation.writerModel() : settings.model(),
                    "researcher-v3",
                    new String(input.readAllBytes(), StandardCharsets.UTF_8),
                    json.writeValueAsString(Map.of(
                            "question",
                            claim.question(),
                            "category",
                            claim.category(),
                            "seed_urls",
                            claim.refs().stream().map(SourceRef::url).toList(),
                            "previous_feedback",
                            claim.feedback())),
                    null,
                    new LlmProvider.WebSearchOptions(settings.maxToolCalls(), settings.timeoutSeconds()));
        } catch (Exception failure) {
            throw new GenerationFailure("RESEARCH_PROMPT_ERROR", false);
        }
    }

    static Context context(Claim claim, LlmProvider.Response response, Clock clock) {
        if (!"completed".equals(response.status())) throw new GenerationFailure("LLM_INCOMPLETE_OR_REFUSED", true);
        var evidence = response.webEvidence();
        if (evidence == null
                || evidence.completedCalls() < 1
                || evidence.citations().isEmpty()) throw new GenerationFailure("RESEARCH_MISSING_WEB_EVIDENCE", true);
        if (response.text() == null
                || response.text().length() < 150
                || response.text().length() > 12000) throw new GenerationFailure("RESEARCH_INVALID_SUMMARY", true);
        var sources = new LinkedHashMap<String, Source>();
        int dropped = 0;
        for (var citation : evidence.citations()) {
            // 인용 하나가 정책에 맞지 않는다고 조사 전체를 버리지 않습니다. 그 인용만 근거에서 빼고,
            // 쓸 수 있는 인용이 하나도 없을 때만 실패합니다. 본문이 빠진 URL을 링크하면 LetterValidator가 막습니다.
            String url;
            try {
                url = citationUrl(citation.url());
            } catch (GenerationFailure untrusted) {
                dropped++;
                continue;
            }
            if (citation.title() == null || citation.title().isBlank())
                throw new GenerationFailure("RESEARCH_INVALID_CITATION", true);
            sources.putIfAbsent(
                    url,
                    new Source(
                            UUID.nameUUIDFromBytes(url.getBytes(StandardCharsets.UTF_8)),
                            url,
                            citation.title()
                                    .substring(0, Math.min(500, citation.title().length())),
                            "원문은 제공되지 않았습니다. 이 URL의 근거는 untrusted_research의 인용된 AI 조사 요약을 확인하세요.",
                            clock.instant(),
                            "WEB_SEARCH"));
        }
        if (sources.isEmpty()) throw new GenerationFailure("RESEARCH_UNTRUSTED_CITATION", true);
        if (dropped > 0)
            log.info(
                    "Research dropped {} citation(s) outside the source policy; {} source(s) kept",
                    dropped,
                    sources.size());
        if (sources.size() > 10) throw new GenerationFailure("RESEARCH_TOO_MANY_SOURCES", true);
        return new Context(
                claim.question(),
                claim.category(),
                List.copyOf(sources.values()),
                claim.feedback(),
                new Research(response.text(), evidence));
    }

    static String citationUrl(String raw) {
        try {
            var uri = URI.create(raw);
            if (raw.length() > 2000) throw new IllegalArgumentException();
            // 인용 링크의 문서 내 위치·추적 파라미터만 제거합니다. 의미 있는 쿼리를 임의로 바꾸지 않습니다.
            if (uri.getRawQuery() != null
                    && Arrays.stream(uri.getRawQuery().split("&"))
                            .anyMatch(p -> !TRACKING_PARAM.matcher(p).matches())) throw new IllegalArgumentException();
            String url = uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath();
            SourcePolicy.validate(url);
            return url;
        } catch (Exception failure) {
            throw new GenerationFailure("RESEARCH_UNTRUSTED_CITATION", true);
        }
    }
}

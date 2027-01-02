package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebResearchTest {
    final Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    final String url = "https://man7.org/linux/man-pages/man7/pthreads.7.html";
    final Claim claim = new Claim(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "프로세스와 스레드는 무엇을 공유하나요?",
            "운영체제",
            List.of(new SourceRef(UUID.randomUUID(), "https://docs.oracle.com/java/", null)),
            GenerationJson.parse("[]"));

    LlmProvider.Response response(int calls, String status, List<LlmProvider.Citation> citations) {
        return new LlmProvider.Response(
                "출처별 조사 요약 및 확인하지 못한 한계. ".repeat(15),
                "research-model",
                null,
                null,
                null,
                status,
                new LlmProvider.WebEvidence(calls, citations, List.of(url)));
    }

    @Test
    void citedSourcesCanDifferFromSeedsAndAreMarkedAsSummariesRatherThanFetchedText() {
        var result = WebResearch.context(
                claim, response(1, "completed", List.of(new LlmProvider.Citation(url, "Linux threads"))), clock);
        assertThat(result.sources()).hasSize(1);
        assertThat(result.sources().getFirst().url()).isEqualTo(url);
        assertThat(result.sources().getFirst().kind()).isEqualTo("WEB_SEARCH");
        assertThat(result.sources().getFirst().content()).contains("원문은 제공되지 않았습니다");
        assertThat(result.research().summary()).contains("출처별 조사");
    }

    @Test
    void urlsInProseOrSearchResultsWithoutCitationsAreInsufficient() {
        assertThatThrownBy(() -> WebResearch.context(claim, response(1, "completed", List.of()), clock))
                .hasMessage("RESEARCH_MISSING_WEB_EVIDENCE");
        assertThatThrownBy(() -> WebResearch.context(
                        claim, response(0, "completed", List.of(new LlmProvider.Citation(url, "Linux"))), clock))
                .hasMessage("RESEARCH_MISSING_WEB_EVIDENCE");
    }

    @Test
    void incompleteResearchCannotBeUsedEvenWithCitations() {
        assertThatThrownBy(() -> WebResearch.context(
                        claim, response(1, "incomplete", List.of(new LlmProvider.Citation(url, "Linux"))), clock))
                .hasMessage("LLM_INCOMPLETE_OR_REFUSED");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "https://evil.test/a",
                "https://man7.org.evil.test/a",
                "https://user@man7.org/a",
                "http://man7.org/a",
                "https://man7.org/a?next=secret",
                "https://127.0.0.1/"
            })
    void untrustedCitationsAreRejected(String raw) {
        assertThatThrownBy(() -> WebResearch.context(
                        claim, response(1, "completed", List.of(new LlmProvider.Citation(raw, "Document"))), clock))
                .hasMessage("RESEARCH_UNTRUSTED_CITATION");
    }
    // 2026-12-17: LinkedIn 추적 파라미터(trk)가 붙은 공식 문서 인용 하나 때문에 조사 전체가 실패했습니다.
    @Test
    void untrustedCitationIsDroppedWhileTrustedOnesAreKept() {
        var result = WebResearch.context(
                claim,
                response(
                        1,
                        "completed",
                        List.of(
                                new LlmProvider.Citation("https://evil.test/a", "Elsewhere"),
                                new LlmProvider.Citation(
                                        "https://docs.spring.io/spring-ai/reference/api/vectordbs.html?trk=article-ssr-frontend-pulse_little-text-block&utm_source=openai",
                                        "Vector DBs"),
                                new LlmProvider.Citation(url, "Linux threads"))),
                clock);
        assertThat(result.sources())
                .extracting(Source::url)
                .containsExactly("https://docs.spring.io/spring-ai/reference/api/vectordbs.html", url);
    }

    @Test
    void meaningfulQueryIsStillRejectedEvenWithTrackingParams() {
        assertThatThrownBy(() -> WebResearch.citationUrl("https://man7.org/a?trk=x&page=2"))
                .hasMessage("RESEARCH_UNTRUSTED_CITATION");
    }

    @Test
    void primarySourcesForPrinciplesAreCitable() {
        // SOLID(LSP) 원전: Liskov & Wing, CMU 기술 보고서
        assertThat(WebResearch.citationUrl(
                        "https://www.cs.cmu.edu/afs/cs/project/venari/www/subtype-tr.html?utm_source=openai"))
                .isEqualTo("https://www.cs.cmu.edu/afs/cs/project/venari/www/subtype-tr.html");
        assertThat(WebResearch.citationUrl(
                        "https://blog.cleancoder.com/uncle-bob/2014/05/08/SingleReponsibilityPrinciple.html"))
                .isEqualTo("https://blog.cleancoder.com/uncle-bob/2014/05/08/SingleReponsibilityPrinciple.html");
    }

    @Test
    void trackingAndAnchorsAreRemovedButEncodedDocumentPathsArePreserved() {
        assertThat(WebResearch.citationUrl(url + "?utm_source=chatgpt.com#DESCRIPTION"))
                .isEqualTo(url);
        assertThat(WebResearch.citationUrl("https://docs.oracle.com/a%2Fb.html#section"))
                .isEqualTo("https://docs.oracle.com/a%2Fb.html");
    }

    @Test
    void duplicateCitationsPreserveRawEvidenceButDoNotDuplicateContextSources() {
        var citations = List.of(
                new LlmProvider.Citation(url, "Linux"), new LlmProvider.Citation(url + "#section", "Linux section"));
        var result = WebResearch.context(claim, response(1, "completed", citations), clock);
        assertThat(result.sources()).hasSize(1);
        assertThat(result.research().evidence().citations()).hasSize(2);
    }

    @Test
    void requestKeepsExternalInputOutOfSystemAndUsesExplicitModelAndLimits() {
        var provider = mock(LlmProvider.class);
        var service = new WebResearch(
                new ResearchProperties("web", "explicit-research-model", 2, 90),
                new GenerationProperties(null, null, "writer-model", "reviewer-model", null, null, 0, 0),
                provider,
                mock(GenerationStore.class),
                new ObjectMapper(),
                clock);
        var request = service.request(claim);
        assertThat(request.model()).isEqualTo("explicit-research-model");
        assertThat(request.webSearch()).isEqualTo(new LlmProvider.WebSearchOptions(2, 90));
        assertThat(request.schema()).isNull();
        assertThat(request.system())
                .doesNotContain(claim.question(), claim.refs().getFirst().url());
        assertThat(request.input()).contains(claim.question(), "seed_urls", "previous_feedback");
    }

    @Test
    void fakeAndDisabledProvidersNeverEnablePaidResearch() {
        var settings = new ResearchProperties(null, null, 0, 0);
        var provider = mock(LlmProvider.class);
        when(provider.name()).thenReturn("fake", "disabled", "openai");
        assertThat(settings.enabled(provider)).isFalse();
        assertThat(settings.enabled(provider)).isFalse();
        assertThat(settings.enabled(provider)).isTrue();
        assertThat(new ResearchProperties("http", null, 0, 0).enabled(provider)).isFalse();
    }

    @Test
    void invalidResearchLimitsFailAtConfigurationTime() {
        assertThatThrownBy(() -> new ResearchProperties("unknown", null, 0, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResearchProperties("web", null, 6, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ResearchProperties("web", null, 1, 181))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

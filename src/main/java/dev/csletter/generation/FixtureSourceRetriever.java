package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import org.springframework.core.io.ClassPathResource;

/** 개발 자료는 LIVE 수집으로 보고하지 않습니다. */
public class FixtureSourceRetriever implements SourceRetriever {
    private final Clock clock;

    public FixtureSourceRetriever(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Source retrieve(SourceRef ref) {
        if (!"deque-v1".equals(ref.fixtureKey()) || !DevelopmentGenerationFixture.SOURCE.equals(ref.url()))
            throw new GenerationFailure("FAKE_REQUIRES_SOURCE_FIXTURE", false);
        try (var in = new ClassPathResource("generation/fixtures/deque-v1.txt").getInputStream()) {
            return new Source(
                    ref.id(),
                    ref.url(),
                    "개발 Fixture: Java Deque 요약",
                    new String(in.readAllBytes(), StandardCharsets.UTF_8),
                    clock.instant(),
                    "FIXTURE");
        } catch (Exception exception) {
            throw new GenerationFailure("SOURCE_FIXTURE_UNAVAILABLE", false);
        }
    }
}

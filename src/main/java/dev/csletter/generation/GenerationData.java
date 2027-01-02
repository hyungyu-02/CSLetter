package dev.csletter.generation;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.*;

public final class GenerationData {
    private GenerationData() {}

    public record SourceRef(UUID id, String url, String fixtureKey) {}

    public record Source(UUID sourceId, String url, String title, String content, Instant fetchedAt, String kind) {}

    public record Claim(
            UUID attemptId, UUID topicId, String question, String category, List<SourceRef> refs, JsonNode feedback) {}

    public record Draft(String title, String markdown, List<String> sourceUrls) {}

    public record Issue(String type, String description) {}

    public record Review(boolean passed, List<Issue> issues) {}

    public record Research(String summary, LlmProvider.WebEvidence evidence) {}

    public record Context(
            String question, String category, List<Source> sources, JsonNode feedback, Research research) {
        public Context(String question, String category, List<Source> sources, JsonNode feedback) {
            this(question, category, sources, feedback, null);
        }
    }
}

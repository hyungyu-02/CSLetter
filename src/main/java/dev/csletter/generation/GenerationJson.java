package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;

/** Provider의 strict schema를 사용해도 응답을 다시 엄격하게 검사합니다. */
public final class GenerationJson {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build());
    private static final Set<String> ISSUE_TYPES = Set.of(
            "FACTUAL_ERROR",
            "SOURCE_CONTRADICTION",
            "MISSING_CONCEPT",
            "WRONG_EXAMPLE",
            "RELEVANCE",
            "LOGIC",
            "VERBOSITY",
            "DIFFICULTY",
            "UNVERIFIABLE");

    private GenerationJson() {}

    public static JsonNode parse(String value) {
        return parse(value, 50000);
    }

    static JsonNode providerResponse(String value) {
        return parse(value, 1048576);
    }

    private static JsonNode parse(String value, int limit) {
        try {
            if (value == null || value.length() > limit) throw new IllegalArgumentException();
            try (var parser = JSON.createParser(value)) {
                JsonNode result = JSON.readTree(parser);
                if (result == null || parser.nextToken() != null) throw new IllegalArgumentException();
                return result;
            }
        } catch (Exception exception) {
            throw new GenerationFailure("INVALID_LLM_JSON", true);
        }
    }

    private static void fields(JsonNode node, Set<String> expected) {
        Set<String> actual = new HashSet<>();
        node.fieldNames().forEachRemaining(actual::add);
        if (!node.isObject() || !actual.equals(expected)) throw new GenerationFailure("INVALID_LLM_SCHEMA", true);
    }

    public static Draft draft(JsonNode node) {
        fields(node, Set.of("title", "markdown", "source_urls"));
        if (!node.path("title").isTextual()
                || !node.path("markdown").isTextual()
                || !node.path("source_urls").isArray()
                || node.path("source_urls").size() < 1
                || node.path("source_urls").size() > 3) throw new GenerationFailure("INVALID_WRITER_SCHEMA", true);
        var urls = new ArrayList<String>();
        for (var url : node.path("source_urls")) {
            if (!url.isTextual() || url.asText().length() > 2000 || urls.contains(url.asText()))
                throw new GenerationFailure("INVALID_WRITER_SCHEMA", true);
            urls.add(url.asText());
        }
        return new Draft(node.path("title").asText(), node.path("markdown").asText(), List.copyOf(urls));
    }

    public static Review review(JsonNode node) {
        fields(node, Set.of("passed", "issues"));
        if (!node.path("passed").isBoolean()
                || !node.path("issues").isArray()
                || node.path("issues").size() > 20) throw new GenerationFailure("INVALID_REVIEWER_SCHEMA", true);
        var issues = new ArrayList<Issue>();
        for (var item : node.path("issues")) {
            fields(item, Set.of("type", "description"));
            if (!item.path("type").isTextual()
                    || !ISSUE_TYPES.contains(item.path("type").asText())
                    || !item.path("description").isTextual()
                    || item.path("description").asText().isBlank()
                    || item.path("description").asText().length() > 1000)
                throw new GenerationFailure("INVALID_REVIEWER_SCHEMA", true);
            issues.add(new Issue(
                    item.path("type").asText(), item.path("description").asText()));
        }
        boolean pass = node.path("passed").asBoolean();
        if (pass != issues.isEmpty()) throw new GenerationFailure("INCONSISTENT_REVIEW", true);
        return new Review(pass, List.copyOf(issues));
    }

    public static JsonNode schema(String role) {
        String text = role.equals("WRITER")
                ? """
                {"type":"object","properties":{"title":{"type":"string"},"markdown":{"type":"string"},"source_urls":{"type":"array","items":{"type":"string"}}},"required":["title","markdown","source_urls"],"additionalProperties":false}
                """
                : """
                {"type":"object","properties":{"passed":{"type":"boolean"},"issues":{"type":"array","items":{"type":"object","properties":{"type":{"type":"string","enum":["FACTUAL_ERROR","SOURCE_CONTRADICTION","MISSING_CONCEPT","WRONG_EXAMPLE","RELEVANCE","LOGIC","VERBOSITY","DIFFICULTY","UNVERIFIABLE"]},"description":{"type":"string"}},"required":["type","description"],"additionalProperties":false}}},"required":["passed","issues"],"additionalProperties":false}
                """;
        return parse(text);
    }

    public static JsonNode usable(LlmProvider.Response response) {
        if (!"completed".equals(response.status())) throw new GenerationFailure("LLM_INCOMPLETE_OR_REFUSED", true);
        return parse(response.text());
    }
}

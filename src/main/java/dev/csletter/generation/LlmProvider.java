package dev.csletter.generation;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;

public interface LlmProvider {
    String name();

    Response complete(Request request);

    record WebSearchOptions(int maxToolCalls, int timeoutSeconds) {}

    record Request(
            String role,
            String model,
            String promptVersion,
            String system,
            String input,
            JsonNode schema,
            WebSearchOptions webSearch,
            UUID attemptId) {
        public Request(
                String role,
                String model,
                String promptVersion,
                String system,
                String input,
                JsonNode schema,
                WebSearchOptions webSearch) {
            this(role, model, promptVersion, system, input, schema, webSearch, null);
        }

        public Request(String role, String model, String promptVersion, String system, String input, JsonNode schema) {
            this(role, model, promptVersion, system, input, schema, null, null);
        }

        public Request forAttempt(UUID id) {
            return new Request(role, model, promptVersion, system, input, schema, webSearch, id);
        }

        @Override
        public String toString() {
            return "LlmRequest[role=" + role + ", input=redacted]";
        }
    }

    record Usage(Long input, Long cachedInput, Long output) {}

    record Citation(String url, String title, Integer startIndex, Integer endIndex) {
        public Citation(String url, String title) {
            this(url, title, null, null);
        }
    }

    record WebEvidence(int completedCalls, List<Citation> citations, List<String> consultedUrls) {
        public WebEvidence {
            citations = List.copyOf(citations);
            consultedUrls = List.copyOf(consultedUrls);
        }
    }

    record Response(
            String text,
            String model,
            String responseId,
            String requestId,
            Usage usage,
            String status,
            WebEvidence webEvidence) {
        public Response(String text, String model, String responseId, String requestId, Usage usage, String status) {
            this(text, model, responseId, requestId, usage, status, null);
        }

        @Override
        public String toString() {
            return "LlmResponse[status=" + status + ", text=redacted]";
        }
    }
}

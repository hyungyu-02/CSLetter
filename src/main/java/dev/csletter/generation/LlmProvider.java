package dev.csletter.generation;

import com.fasterxml.jackson.databind.JsonNode;

public interface LlmProvider {
    String name();
    Response complete(Request request);
    record Request(String role, String model, String promptVersion, String system, String input, JsonNode schema) {
        @Override public String toString() { return "LlmRequest[role=" + role + ", input=redacted]"; }
    }
    record Usage(Long input, Long cachedInput, Long output) {}
    record Response(String text, String model, String responseId, String requestId, Usage usage, String status) {
        @Override public String toString() { return "LlmResponse[status=" + status + ", text=redacted]"; }
    }
}

package dev.csletter.generation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Map;
import java.util.function.Supplier;

/** Test-only allowlist export. Never serialize settings, exceptions, or the whole store view. */
final class LiveLlmReport {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path directory;

    LiveLlmReport(Path directory) {
        this.directory = directory;
    }

    @FunctionalInterface
    interface TestBody {
        void run() throws Throwable;
    }

    void run(
            String question,
            String writerModel,
            String reviewerModel,
            TestBody body,
            Supplier<Map<String, Object>> snapshot,
            Supplier<Map<String, Object>> revision)
            throws Throwable {
        // Fail before any paid work if old artifacts cannot be removed.
        Files.createDirectories(directory);
        Files.deleteIfExists(directory.resolve("letter.md"));
        Files.deleteIfExists(directory.resolve("report.json"));
        Throwable original = null;
        try {
            body.run();
        } catch (Throwable failure) {
            original = failure;
            throw failure;
        } finally {
            try {
                ObjectNode report = base(question, writerModel, reviewerModel, original == null);
                Map<String, Object> view;
                try {
                    view = snapshot.get();
                } catch (RuntimeException unavailable) {
                    report.put("test_result", "FAILED");
                    report.put("snapshot_available", false);
                    report.put("export_error", "SNAPSHOT_UNAVAILABLE");
                    write(report);
                    throw new IOException("Live LLM report snapshot unavailable");
                }
                report.put("snapshot_available", true);
                populate(report, JSON.valueToTree(view));
                write(report); // Preserve intermediate results even if revision export fails.
                if ("SUCCEEDED".equals(report.path("generation_status").asText())) {
                    try {
                        Map<String, Object> finalRevision = revision.get();
                        Files.writeString(
                                directory.resolve("letter.md"),
                                "Topic 질문: " + question + "\n\n# " + finalRevision.get("title") + "\n\n"
                                        + finalRevision.get("content_markdown") + "\n",
                                StandardCharsets.UTF_8);
                    } catch (Exception unavailable) {
                        Files.deleteIfExists(directory.resolve("letter.md"));
                        report.put("test_result", "FAILED");
                        report.put("export_error", "LETTER_EXPORT_FAILED");
                        write(report);
                        throw new IOException("Live LLM letter export failed");
                    }
                }
            } catch (Exception exportFailure) {
                // Do not attach raw exception messages: they may contain credentials or DB details.
                var safe = new IOException("Live LLM result export failed; inspect local report availability");
                if (original != null) original.addSuppressed(safe);
                else throw safe;
            }
        }
    }

    private ObjectNode base(String question, String writerModel, String reviewerModel, boolean passed) {
        var report = JSON.createObjectNode();
        report.put("test_result", passed ? "SUCCEEDED" : "FAILED");
        report.put("topic_question", question);
        report.putObject("models")
                .put("writer_requested_model", writerModel)
                .put("reviewer_requested_model", reviewerModel);
        return report;
    }

    private void populate(ObjectNode report, JsonNode view) {
        var job = view.path("job");
        report.set("generation_status", job.path("status"));
        report.set("failure_stage", job.path("failure_stage"));
        report.set("failure_code", job.path("failure_code"));
        var attempts = view.path("attempts");
        var latest = attempts.isArray() && !attempts.isEmpty()
                ? attempts.get(attempts.size() - 1)
                : MissingNode.getInstance();
        var draft = latest.path("draft");
        var review = latest.path("review");
        var writer = report.putObject("writer");
        writer.put("draft_exists", draft.isObject());
        writer.set("draft", select(draft, "title", "markdown", "source_urls"));
        writer.set("source_urls", draft.path("source_urls"));
        var reviewer = report.putObject("reviewer");
        reviewer.set("passed", review.path("passed"));
        reviewer.set("issues", issues(review.path("issues")));
        reviewer.set("revision_requests", issues(review.path("issues")));
        var rules = report.putObject("rule_validator");
        var researcher = report.putObject("researcher");
        var evidence = latest.path("research").path("evidence");
        researcher.set("completed_web_calls", evidence.path("completedCalls"));
        var citations = researcher.putArray("citations");
        for (var citation : evidence.path("citations"))
            citations.add(select(citation, "url", "title", "startIndex", "endIndex"));
        var ruleIssues = latest.path("rule_issues");
        rules.set("passed", ruleIssues.isArray() ? BooleanNode.valueOf(ruleIssues.isEmpty()) : NullNode.instance);
        rules.set("rule_issues", issues(ruleIssues));
        var calls = report.putArray("calls");
        for (var call : view.path("calls")) {
            if (!call.path("role").asText().matches("RESEARCHER|WRITER|REVIEWER")) continue;
            var exported = select(
                    call,
                    "role",
                    "status",
                    "requested_model",
                    "actual_model",
                    "prompt_version",
                    "failure_code",
                    "input_tokens",
                    "cached_input_tokens",
                    "output_tokens");
            exported.put(
                    "response_received",
                    !call.path("actual_model").isNull()
                            && !call.path("actual_model").isMissingNode());
            calls.add(exported);
        }
        var sources = report.putArray("source_evidence");
        for (var source : view.path("sources")) sources.add(select(source, "url", "kind", "content_sha256"));
        var usage = report.putObject("usage");
        summarize(writer, usage.putObject("writer"), calls, "WRITER");
        summarize(reviewer, usage.putObject("reviewer"), calls, "REVIEWER");
        summarize(researcher, usage.putObject("researcher"), calls, "RESEARCHER");
        var total = usage.putObject("total");
        for (String field : new String[] {"input_tokens", "cached_input_tokens", "output_tokens"}) {
            var w = usage.path("writer").path(field);
            var r = usage.path("reviewer").path(field);
            var researchUsage = usage.path("researcher").path(field);
            boolean usedResearch = researcher.path("call_count").asInt() > 0;
            total.set(
                    field,
                    w.isIntegralNumber() && r.isIntegralNumber() && (!usedResearch || researchUsage.isIntegralNumber())
                            ? BigIntegerNode.valueOf(w.bigIntegerValue()
                                    .add(r.bigIntegerValue())
                                    .add(usedResearch ? researchUsage.bigIntegerValue() : java.math.BigInteger.ZERO))
                            : NullNode.instance);
        }
        report.put(
                "call_count_semantics",
                "Stored call records; budget rejection may occur before HTTP. Exact HTTP attempt count is not available.");
    }

    private void summarize(ObjectNode role, ObjectNode usage, ArrayNode calls, String name) {
        var selected = JSON.createArrayNode();
        for (var call : calls) if (name.equals(call.path("role").asText())) selected.add(call);
        role.put("call_count", selected.size());
        role.set(
                "call_succeeded",
                selected.isEmpty()
                        ? NullNode.instance
                        : BooleanNode.valueOf(java.util.stream.StreamSupport.stream(selected.spliterator(), false)
                                .allMatch(call ->
                                        "RECEIVED".equals(call.path("status").asText()))));
        for (String field : new String[] {"input_tokens", "cached_input_tokens", "output_tokens"}) {
            java.math.BigInteger sum = java.math.BigInteger.ZERO;
            boolean complete = !selected.isEmpty();
            for (var call : selected) {
                if (!call.path(field).isIntegralNumber()) complete = false;
                else sum = sum.add(call.path(field).bigIntegerValue());
            }
            usage.set(field, complete ? BigIntegerNode.valueOf(sum) : NullNode.instance);
        }
    }

    private ObjectNode select(JsonNode source, String... fields) {
        var result = JSON.createObjectNode();
        for (String field : fields)
            result.set(field, source.path(field).isMissingNode() ? NullNode.instance : source.path(field));
        return result;
    }

    private JsonNode issues(JsonNode source) {
        if (!source.isArray()) return NullNode.instance;
        var result = JSON.createArrayNode();
        for (var issue : source) result.add(select(issue, "type", "description"));
        return result;
    }

    private void write(ObjectNode report) throws IOException {
        Files.writeString(
                directory.resolve("report.json"),
                JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report) + "\n",
                StandardCharsets.UTF_8);
    }
}

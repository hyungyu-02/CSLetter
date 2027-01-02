package dev.csletter.generation;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LiveLlmReportTest {
    @TempDir
    Path directory;

    final ObjectMapper json = new ObjectMapper();
    static final String URL = "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Deque.html";

    ObjectNode view() {
        var view = json.createObjectNode();
        view.putObject("job")
                .put("status", "SUCCEEDED")
                .putNull("failure_stage")
                .putNull("failure_code");
        var attempt = view.putArray("attempts").addObject();
        attempt.putObject("draft")
                .put("title", "질문")
                .put("markdown", "## 설명\n학습 본문 [출처](" + URL + ")")
                .putArray("source_urls")
                .add(URL);
        attempt.putObject("review").put("passed", true).putArray("issues");
        attempt.putArray("rule_issues");
        var calls = view.putArray("calls");
        for (String role : List.of("WRITER", "REVIEWER"))
            calls.addObject()
                    .put("role", role)
                    .put("status", "RECEIVED")
                    .put("requested_model", "requested-" + role)
                    .put("actual_model", "actual-" + role)
                    .put("input_tokens", 100)
                    .put("cached_input_tokens", 10)
                    .put("output_tokens", 200);
        return view;
    }

    Map<String, Object> snapshot(ObjectNode view) {
        return json.convertValue(view, new com.fasterxml.jackson.core.type.TypeReference<>() {});
    }

    Map<String, Object> revision() {
        return Map.of("title", "질문", "content_markdown", "## 최종 본문\n한국어 내용 [출처](" + URL + ")");
    }

    JsonNode saved() throws IOException {
        return json.readTree(directory.resolve("report.json").toFile());
    }

    void run(ObjectNode view, LiveLlmReport.TestBody body) throws Throwable {
        new LiveLlmReport(directory).run("질문", "writer", "reviewer", body, () -> snapshot(view), this::revision);
    }

    @Test
    void successWritesPublishedMarkdownAndPerCallUsage() throws Throwable {
        run(view(), () -> {});
        var report = saved();
        assertThat(report.path("test_result").asText()).isEqualTo("SUCCEEDED");
        assertThat(report.path("models").path("writer_requested_model").asText())
                .isEqualTo("writer");
        assertThat(report.path("calls").get(0).path("actual_model").asText()).isEqualTo("actual-WRITER");
        assertThat(report.at("/writer/call_count").asInt()).isEqualTo(1);
        assertThat(report.at("/writer/call_succeeded").asBoolean()).isTrue();
        assertThat(report.at("/reviewer/passed").asBoolean()).isTrue();
        assertThat(report.at("/rule_validator/passed").asBoolean()).isTrue();
        assertThat(report.at("/usage/total/input_tokens").asInt()).isEqualTo(200);
        assertThat(report.at("/usage/total/cached_input_tokens").asInt()).isEqualTo(20);
        assertThat(report.at("/usage/total/output_tokens").asInt()).isEqualTo(400);
        assertThat(Files.readString(directory.resolve("letter.md"))).contains("Topic 질문: 질문", "# 질문", "## 최종 본문", URL);
    }

    @Test
    void unknownUsageStaysNullIncludingTotals() throws Throwable {
        var view = view();
        ((ObjectNode) view.path("calls").get(0))
                .putNull("input_tokens")
                .putNull("cached_input_tokens")
                .putNull("output_tokens");
        run(view, () -> {});
        var report = saved();
        for (String field : List.of("input_tokens", "cached_input_tokens", "output_tokens")) {
            assertThat(report.at("/usage/writer/" + field).isNull()).isTrue();
            assertThat(report.at("/usage/total/" + field).isNull()).isTrue();
        }
        assertThat(report.at("/usage/reviewer/input_tokens").asInt()).isEqualTo(100);
    }

    @Test
    void researchUsageAndCitationsAreIncludedWithoutExportingResearchBody() throws Throwable {
        var view = view();
        ((ArrayNode) view.path("calls"))
                .addObject()
                .put("role", "RESEARCHER")
                .put("status", "RECEIVED")
                .put("requested_model", "research-model")
                .put("input_tokens", 50)
                .put("cached_input_tokens", 5)
                .put("output_tokens", 75);
        var research = ((ObjectNode) view.path("attempts").get(0)).putObject("research");
        research.put("summary", "forbidden-research-body");
        var evidence = research.putObject("evidence").put("completedCalls", 2);
        evidence.putArray("citations")
                .addObject()
                .put("url", URL)
                .put("title", "Deque")
                .put("startIndex", 0)
                .put("endIndex", 10);
        run(view, () -> {});
        assertThat(saved().at("/researcher/call_count").asInt()).isEqualTo(1);
        assertThat(saved().at("/researcher/citations/0/url").asText()).isEqualTo(URL);
        assertThat(saved().at("/usage/total/input_tokens").asInt()).isEqualTo(250);
        assertThat(Files.readString(directory.resolve("report.json"))).doesNotContain("forbidden-research-body");
        ((ObjectNode) view.path("calls").get(2)).putNull("input_tokens");
        run(view, () -> {});
        assertThat(saved().at("/usage/total/input_tokens").isNull()).isTrue();
    }

    @Test
    void comparisonMetadataIncludesVersionsAndDigestsWithoutPromptOrSourceBody() throws Throwable {
        var view = view();
        ((ObjectNode) view.path("calls").get(0))
                .put("prompt_version", "writer-v2")
                .put("system", "forbidden-prompt-body");
        ((ObjectNode) view.path("calls").get(1)).put("prompt_version", "reviewer-v2");
        view.putArray("sources")
                .addObject()
                .put("url", URL)
                .put("kind", "LIVE")
                .put("content_sha256", "a".repeat(64))
                .put("content", "forbidden-source-body");
        run(view, () -> {});
        assertThat(saved().at("/calls/0/prompt_version").asText()).isEqualTo("writer-v2");
        assertThat(saved().at("/calls/1/prompt_version").asText()).isEqualTo("reviewer-v2");
        assertThat(saved().at("/source_evidence/0/content_sha256").asText()).isEqualTo("a".repeat(64));
        assertThat(saved().at("/source_evidence/0/url").asText()).isEqualTo(URL);
        assertThat(Files.readString(directory.resolve("report.json")))
                .doesNotContain("forbidden-prompt-body", "forbidden-source-body");
    }

    @ParameterizedTest
    @CsvSource({"REVIEWER,LLM_TIMEOUT", "REVIEW,REVIEW_REJECTED", "RULE,RULE_REJECTED", "WRITER,INVALID_LLM_JSON"})
    void failurePreservesAvailableEvidenceAndOriginalAssertion(String stage, String code) throws Throwable {
        var view = view();
        ((ObjectNode) view.path("job"))
                .put("status", "WAITING")
                .put("failure_stage", stage)
                .put("failure_code", code);
        var attempt = (ObjectNode) view.path("attempts").get(0);
        if (stage.equals("WRITER")) attempt.putNull("draft");
        if (stage.equals("WRITER") || stage.equals("REVIEWER")) attempt.putNull("review");
        if (!stage.equals("RULE")) attempt.putNull("rule_issues");
        if (stage.equals("REVIEW")) {
            ((ObjectNode) attempt.path("review"))
                    .put("passed", false)
                    .putArray("issues")
                    .addObject()
                    .put("type", "FACTUAL_ERROR")
                    .put("description", "설명 수정 필요");
        }
        if (stage.equals("RULE"))
            ((ArrayNode) attempt.path("rule_issues"))
                    .addObject()
                    .put("type", "TITLE")
                    .put("description", "제목 수정");
        var calls = (ArrayNode) view.path("calls");
        if (stage.equals("WRITER")) calls.remove(1);
        if (stage.equals("WRITER") || stage.equals("REVIEWER"))
            ((ObjectNode) calls.get(calls.size() - 1)).put("status", "FAILED");
        var original = new AssertionError("original assertion");
        assertThatThrownBy(() -> run(view, () -> {
                    throw original;
                }))
                .isSameAs(original);
        var report = saved();
        assertThat(report.path("test_result").asText()).isEqualTo("FAILED");
        assertThat(report.path("failure_code").asText()).isEqualTo(code);
        assertThat(report.path("failure_stage").asText()).isEqualTo(stage);
        assertThat(report.at("/writer/draft_exists").asBoolean()).isEqualTo(!stage.equals("WRITER"));
        if (stage.equals("REVIEW"))
            assertThat(report.at("/reviewer/revision_requests/0/description").asText())
                    .isEqualTo("설명 수정 필요");
        if (stage.equals("RULE"))
            assertThat(report.at("/rule_validator/passed").asBoolean()).isFalse();
        else assertThat(report.at("/rule_validator/passed").isNull()).isTrue();
        if (stage.equals("WRITER"))
            assertThat(report.at("/reviewer/call_succeeded").isNull()).isTrue();
        assertThat(directory.resolve("letter.md")).doesNotExist();
    }

    @Test
    void rerunRemovesOldLetterAndDoesNotTreatMissingReviewAsPass() throws Throwable {
        run(view(), () -> {});
        var view = view();
        ((ObjectNode) view.path("job")).put("status", "DEFERRED");
        view.putArray("attempts");
        view.putArray("calls");
        assertThatThrownBy(() -> run(view, () -> {
                    throw new AssertionError();
                }))
                .isInstanceOf(AssertionError.class);
        assertThat(directory.resolve("letter.md")).doesNotExist();
        assertThat(saved().at("/reviewer/passed").isNull()).isTrue();
        assertThat(saved().at("/usage/total/output_tokens").isNull()).isTrue();
    }

    @Test
    void allowlistOmitsSecretsHeadersAndUnrelatedStoreData() throws Throwable {
        var view = view();
        view.put("api_key", "forbidden-sentinel");
        ((ObjectNode) view.path("job")).put("Authorization", "forbidden-sentinel");
        ((ObjectNode) view.path("calls").get(0)).put("headers", "forbidden-sentinel");
        ((ObjectNode) view.path("attempts").get(0).path("draft")).put("session", "forbidden-sentinel");
        run(view, () -> {});
        assertThat(Files.readString(directory.resolve("report.json")))
                .doesNotContain("forbidden-sentinel", "Authorization", "api_key", "headers", "session");
    }

    @Test
    void snapshotFailureWritesMinimalFailureWithoutMaskingOriginalOrLeakingException() {
        var original = new AssertionError("original");
        assertThatThrownBy(() -> new LiveLlmReport(directory)
                        .run(
                                "質問",
                                "w",
                                "r",
                                () -> {
                                    throw original;
                                },
                                () -> {
                                    throw new IllegalStateException("forbidden-sentinel");
                                },
                                this::revision))
                .isSameAs(original)
                .satisfies(f -> assertThat(f.getSuppressed()).hasSize(1));
        assertThatCode(() -> {
                    assertThat(saved().path("snapshot_available").asBoolean()).isFalse();
                    assertThat(Files.readString(directory.resolve("report.json")))
                            .doesNotContain("forbidden-sentinel");
                })
                .doesNotThrowAnyException();
    }

    @Test
    void exportFailureAfterPassingBodyFailsTestAndPreservesJson() {
        assertThatThrownBy(
                        () -> new LiveLlmReport(directory).run("질문", "w", "r", () -> {}, () -> snapshot(view()), () -> {
                            throw new IllegalStateException("forbidden-sentinel");
                        }))
                .isInstanceOf(IOException.class)
                .hasMessageNotContaining("forbidden-sentinel");
        assertThatCode(() -> {
                    assertThat(saved().path("export_error").asText()).isEqualTo("LETTER_EXPORT_FAILED");
                    assertThat(saved().path("test_result").asText()).isEqualTo("FAILED");
                })
                .doesNotThrowAnyException();
    }

    @Test
    void fileWriteFailureDoesNotReplaceOriginalAssertion() {
        var original = new AssertionError("original assertion");
        assertThatThrownBy(() -> run(view(), () -> {
                    Files.createDirectory(directory.resolve("report.json"));
                    throw original;
                }))
                .isSameAs(original)
                .satisfies(failure -> {
                    assertThat(failure.getSuppressed()).hasSize(1);
                    assertThat(failure.getSuppressed()[0])
                            .isInstanceOf(IOException.class)
                            .hasMessage("Live LLM result export failed; inspect local report availability");
                });
    }

    @Test
    void unwritableOutputStopsBeforeTestBody() throws IOException {
        var file = directory.resolve("file");
        Files.writeString(file, "occupied");
        boolean[] called = {false};
        assertThatThrownBy(() -> new LiveLlmReport(file)
                        .run("q", "w", "r", () -> called[0] = true, () -> snapshot(view()), this::revision))
                .isInstanceOf(IOException.class);
        assertThat(called[0]).isFalse();
    }
}

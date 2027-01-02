package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import com.fasterxml.jackson.databind.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

/** GenerationStore가 작업 소유권을 확인한 뒤 같은 트랜잭션에서 시도별 결과를 기록합니다. */
final class GenerationAttemptWriter {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    GenerationAttemptWriter(JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    void source(Claim claim, SourceRef ref, Source source, String failure) {
        String digest = null;
        if (source != null) {
            try {
                digest = HexFormat.of()
                        .formatHex(java.security.MessageDigest.getInstance("SHA-256")
                                .digest(source.content().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            } catch (Exception exception) {
                throw new IllegalStateException("Digest unavailable");
            }
        }
        jdbc.update(
                "INSERT INTO generation_sources(attempt_id,source_id,url,title,fetched_at,kind,content,content_sha256,failure_code) VALUES(?,?,?,?,?,?,?,?,?)",
                claim.attemptId(),
                ref.id(),
                ref.url(),
                source == null ? null : source.title(),
                Timestamp.from(source == null ? clock.instant() : source.fetchedAt()),
                source == null ? "FAILED" : source.kind(),
                source == null ? null : source.content(),
                digest,
                failure);
    }

    void callStarted(Claim claim, LlmProvider.Request request, String provider) {
        jdbc.update(
                "INSERT INTO generation_calls(attempt_id,role,provider,requested_model,prompt_version,status,created_at) VALUES(?,?,?,?,?,'STARTED',?)",
                claim.attemptId(),
                request.role(),
                provider,
                request.model(),
                request.promptVersion(),
                Timestamp.from(clock.instant()));
    }

    void callReceived(Claim claim, String role, LlmProvider.Response response) {
        var usage = response.usage();
        jdbc.update(
                "UPDATE generation_calls SET status='RECEIVED',actual_model=?,response_id=?,request_id=?,input_tokens=?,cached_input_tokens=?,output_tokens=? WHERE attempt_id=? AND role=?",
                response.model(),
                response.responseId(),
                response.requestId(),
                usage == null ? null : usage.input(),
                usage == null ? null : usage.cachedInput(),
                usage == null ? null : usage.output(),
                claim.attemptId(),
                role);
    }

    void draft(Claim claim, JsonNode draft) {
        jdbc.update(
                "UPDATE generation_attempts SET draft=CAST(? AS JSONB) WHERE id=?",
                draft.toString(),
                claim.attemptId());
    }

    void review(Claim claim, JsonNode review) {
        jdbc.update(
                "UPDATE generation_attempts SET review=CAST(? AS JSONB) WHERE id=?",
                review.toString(),
                claim.attemptId());
    }

    void research(Claim claim, Research research) {
        jdbc.update(
                "UPDATE generation_attempts SET research=CAST(? AS JSONB) WHERE id=?",
                json.valueToTree(research).toString(),
                claim.attemptId());
    }

    void rules(Claim claim, List<Issue> issues) {
        jdbc.update(
                "UPDATE generation_attempts SET rule_issues=CAST(? AS JSONB) WHERE id=?",
                json.valueToTree(issues).toString(),
                claim.attemptId());
    }
}

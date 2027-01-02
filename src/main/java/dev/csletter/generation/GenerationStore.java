package dev.csletter.generation;

import static dev.csletter.generation.GenerationData.*;

import com.fasterxml.jackson.databind.*;
import dev.csletter.curriculum.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 이 클래스는 DB만 처리합니다. 수집/LLM 호출은 트랜잭션 밖에서 수행합니다. */
@Service
@Transactional
public class GenerationStore {
    private final TopicRepository topics;
    private final LetterRepository letters;
    private final CurriculumService curriculum;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final LlmProvider provider;
    private final LlmCallBudget budget;
    private final ResearchProperties research;

    public GenerationStore(
            TopicRepository topics,
            LetterRepository letters,
            CurriculumService curriculum,
            JdbcTemplate jdbc,
            ObjectMapper json,
            Clock clock,
            LlmProvider provider,
            LlmCallBudget budget,
            ResearchProperties research) {
        this.topics = topics;
        this.letters = letters;
        this.curriculum = curriculum;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.provider = provider;
        this.budget = budget;
        this.research = research;
    }

    public UUID addSource(UUID topicId, String url, String fixtureKey) {
        SourcePolicy.validate(url);
        topics.lockById(topicId).orElseThrow(() -> new GenerationFailure("TOPIC_NOT_FOUND", false));
        UUID id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO topic_sources(id,topic_id,url,fixture_key) VALUES(?,?,?,?) ON CONFLICT(topic_id,url) DO NOTHING",
                id,
                topicId,
                url,
                fixtureKey);
        if (jdbc.queryForObject("SELECT count(*) FROM topic_sources WHERE topic_id=?", Integer.class, topicId) > 3)
            throw new GenerationFailure("TOO_MANY_SOURCES", false);
        return jdbc.queryForObject("SELECT id FROM topic_sources WHERE topic_id=? AND url=?", UUID.class, topicId, url);
    }

    public Optional<UUID> nextTopic() {
        return nextTopic(null);
    }

    public Optional<UUID> nextTopic(List<UUID> allowed) {
        return nextTopic(allowed, false);
    }
    /** 자동화는 앞선 공백이 대기 중이거나 Source가 없어도 뒤 주제로 넘어가지 않습니다. */
    public Optional<UUID> nextSourcedTopic(List<UUID> allowed) {
        return firstIncompleteTopic(allowed).flatMap(id -> nextTopic(List.of(id), true));
    }

    public Optional<UUID> firstIncompleteTopic(List<UUID> allowed) {
        if (allowed != null && allowed.isEmpty()) return Optional.empty();
        String restriction = allowed == null
                ? ""
                : " AND t.id IN (" + String.join(",", Collections.nCopies(allowed.size(), "?")) + ")";
        Object[] args = allowed == null ? new Object[0] : allowed.toArray();
        return jdbc
                .queryForList(
                        "SELECT t.id FROM topics t WHERE t.status IN ('PENDING','DEFERRED') AND NOT EXISTS(SELECT 1 FROM letters l WHERE l.topic_id=t.id)"
                                + restriction + " ORDER BY t.sort_order,t.id LIMIT 1",
                        UUID.class,
                        args)
                .stream()
                .findFirst();
    }

    private Optional<UUID> nextTopic(List<UUID> allowed, boolean sourced) {
        if (allowed != null && allowed.isEmpty()) return Optional.empty();
        String restriction = allowed == null
                ? ""
                : " AND t.id IN (" + String.join(",", Collections.nCopies(allowed.size(), "?")) + ") ";
        if (sourced) restriction += " AND EXISTS(SELECT 1 FROM topic_sources x WHERE x.topic_id=t.id) ";
        var args = new ArrayList<Object>(
                List.of(ts(clock.instant()), ts(clock.instant().minus(Duration.ofMinutes(10)))));
        if (allowed != null) args.addAll(allowed);
        return jdbc
                .queryForList(
                        """
                SELECT t.id FROM topics t LEFT JOIN topic_generation_jobs j ON j.topic_id=t.id
                WHERE t.status IN ('PENDING','DEFERRED') AND NOT EXISTS(SELECT 1 FROM letters l WHERE l.topic_id=t.id)
                AND (j.topic_id IS NULL OR j.status='READY' OR (j.status IN ('WAITING','DEFERRED') AND j.retry_at<=?)
                    OR (j.status='PROCESSING' AND j.started_at<=?))
                """
                                + restriction + " ORDER BY t.sort_order,t.id LIMIT 1",
                        UUID.class,
                        args.toArray())
                .stream()
                .findFirst();
    }

    public Optional<Claim> claim(UUID topicId) {
        var topic = topics.lockById(topicId).orElseThrow(() -> new GenerationFailure("TOPIC_NOT_FOUND", false));
        if (letters.findByTopicId(topicId).isPresent() || topic.getStatus() == TopicStatus.ARCHIVED)
            return Optional.empty();
        Instant now = clock.instant();
        if (cooldown().filter(at -> now.isBefore(at)).isPresent()) return Optional.empty();
        jdbc.update("INSERT INTO topic_generation_jobs(topic_id) VALUES(?) ON CONFLICT DO NOTHING", topicId);
        var row = job(topicId);
        String status = (String) row.get("status");
        if (Set.of("SUCCEEDED", "CANCELLED").contains(status)) return Optional.empty();
        if (status.equals("PROCESSING")) {
            if (now.isBefore(at(row.get("started_at")).plus(Duration.ofMinutes(10)))) return Optional.empty();
            jdbc.update(
                    "UPDATE generation_attempts SET status='ABANDONED',completed_at=?,failure_stage='RECOVERY',failure_code='LEASE_EXPIRED' WHERE id=? AND status='PROCESSING'",
                    ts(now),
                    row.get("lease_token"));
            jdbc.update(
                    "UPDATE generation_calls SET status='UNKNOWN',failure_code='LEASE_EXPIRED' WHERE attempt_id=? AND status='STARTED'",
                    row.get("lease_token"));
            budget.release((UUID) row.get("lease_token"));
            failJob(topic, row, "RECOVERY", new GenerationFailure("LEASE_EXPIRED", true), now);
            row = job(topicId);
            status = (String) row.get("status");
        }
        Instant retry = at(row.get("retry_at"));
        if (retry != null && now.isBefore(retry)) return Optional.empty();
        if (status.equals("DEFERRED")) {
            jdbc.update(
                    "UPDATE topic_generation_jobs SET cycle=cycle+1,attempt_count=0,status='READY',retry_at=NULL WHERE topic_id=?",
                    topicId);
            row = job(topicId);
        }
        if (((Number) row.get("attempt_count")).intValue() >= 4) return Optional.empty();
        UUID id = UUID.randomUUID();
        int attempt = ((Number) row.get("attempt_count")).intValue() + 1;
        var previous = jdbc.queryForList(
                "SELECT (CASE WHEN rule_issues IS NOT NULL AND rule_issues<>'[]'::jsonb THEN rule_issues ELSE COALESCE(review,'[]'::jsonb) END)::text FROM generation_attempts WHERE topic_id=? ORDER BY cycle DESC,attempt DESC LIMIT 1",
                String.class,
                topicId);
        JsonNode feedback = previous.isEmpty() ? json.createArrayNode() : tree(previous.getFirst());
        jdbc.update(
                "INSERT INTO generation_attempts(id,topic_id,cycle,attempt,question,category,status,started_at) VALUES(?,?,?,?,?,?,'PROCESSING',?)",
                id,
                topicId,
                row.get("cycle"),
                attempt,
                topic.getQuestion(),
                topic.getCategory(),
                ts(now));
        if (provider.name().equals("openai") && !budget.allocate(id, research.enabled(provider) ? 3 : 2)) {
            jdbc.update("DELETE FROM generation_attempts WHERE id=?", id);
            jdbc.update(
                    "UPDATE topic_generation_jobs SET status='WAITING',lease_token=NULL,started_at=NULL,retry_at=?,failure_stage='BUDGET',failure_code=? WHERE topic_id=?",
                    ts(budget.retryAt()),
                    budget.blockedCode(),
                    topicId);
            return Optional.empty();
        }
        jdbc.update(
                "UPDATE topic_generation_jobs SET status='PROCESSING',attempt_count=?,lease_token=?,started_at=?,completed_at=NULL,retry_at=NULL,failure_stage=NULL,failure_code=NULL WHERE topic_id=?",
                attempt,
                id,
                ts(now),
                topicId);
        var refs = jdbc.query(
                "SELECT id,url,fixture_key FROM topic_sources WHERE topic_id=? ORDER BY url",
                (r, n) -> new SourceRef(r.getObject(1, UUID.class), r.getString(2), r.getString(3)),
                topicId);
        return Optional.of(
                new Claim(id, topicId, topic.getQuestion(), topic.getCategory(), List.copyOf(refs), feedback));
    }
    /** 관리자가 남은 대기 시간을 없앱니다. 하루 호출 상한과 Provider 대기는 claim()이 그대로 지킵니다. */
    public void endWait(UUID topicId) {
        var topic = topics.lockById(topicId).orElseThrow(() -> new GenerationFailure("TOPIC_NOT_FOUND", false));
        if (topic.getStatus() == TopicStatus.ARCHIVED
                || letters.findByTopicId(topicId).isPresent()) throw new GenerationFailure("TOPIC_ALREADY_DONE", false);
        if (jdbc.queryForObject("SELECT count(*) FROM topic_sources WHERE topic_id=?", Integer.class, topicId) == 0)
            throw new GenerationFailure("NO_SOURCE_REFERENCES", false);
        if (jdbc.queryForObject(
                        "SELECT count(*) FROM topic_generation_jobs WHERE topic_id=? AND status='PROCESSING' AND started_at>?",
                        Integer.class,
                        topicId,
                        ts(clock.instant().minus(Duration.ofMinutes(10))))
                > 0) throw new GenerationFailure("GENERATION_IN_PROGRESS", false);
        jdbc.update(
                "UPDATE topic_generation_jobs SET retry_at=? WHERE topic_id=? AND status IN ('WAITING','DEFERRED')",
                ts(clock.instant()),
                topicId);
    }

    public void source(Claim claim, SourceRef ref, Source source, String failure) {
        if (!owner(claim)) return;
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
                ts(source == null ? clock.instant() : source.fetchedAt()),
                source == null ? "FAILED" : source.kind(),
                source == null ? null : source.content(),
                digest,
                failure);
    }

    public void callStarted(Claim claim, LlmProvider.Request request) {
        if (!owner(claim)) throw new GenerationFailure("LEASE_LOST", false);
        cooldown().filter(at -> clock.instant().isBefore(at)).ifPresent(at -> {
            throw new GenerationFailure("LLM_RATE_LIMIT", true, Duration.between(clock.instant(), at));
        });
        jdbc.update(
                "INSERT INTO generation_calls(attempt_id,role,provider,requested_model,prompt_version,status,created_at) VALUES(?,?,?,?,?,'STARTED',?)",
                claim.attemptId(),
                request.role(),
                provider.name(),
                request.model(),
                request.promptVersion(),
                ts(clock.instant()));
    }

    public void callReceived(Claim claim, String role, LlmProvider.Response response) {
        if (!owner(claim)) throw new GenerationFailure("LEASE_LOST", false);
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

    public void draft(Claim claim, JsonNode draft) {
        if (owner(claim))
            jdbc.update(
                    "UPDATE generation_attempts SET draft=CAST(? AS JSONB) WHERE id=?",
                    draft.toString(),
                    claim.attemptId());
    }

    public void review(Claim claim, JsonNode review) {
        if (owner(claim))
            jdbc.update(
                    "UPDATE generation_attempts SET review=CAST(? AS JSONB) WHERE id=?",
                    review.toString(),
                    claim.attemptId());
    }

    public void research(Claim claim, Research research) {
        if (!owner(claim)) throw new GenerationFailure("LEASE_LOST", false);
        jdbc.update(
                "UPDATE generation_attempts SET research=CAST(? AS JSONB) WHERE id=?",
                json.valueToTree(research).toString(),
                claim.attemptId());
    }

    public void rules(Claim claim, List<Issue> issues) {
        if (owner(claim))
            jdbc.update(
                    "UPDATE generation_attempts SET rule_issues=CAST(? AS JSONB) WHERE id=?",
                    json.valueToTree(issues).toString(),
                    claim.attemptId());
    }

    public boolean publish(Claim claim, Draft draft) {
        var topic = topics.lockById(claim.topicId()).orElseThrow();
        if (!owner(claim)) return false;
        if (topic.getStatus() == TopicStatus.ARCHIVED
                || letters.findByTopicId(claim.topicId()).isPresent()) {
            jdbc.update(
                    "UPDATE generation_attempts SET status='FAILED',completed_at=?,failure_stage='DB_SAVE',failure_code='TOPIC_CHANGED' WHERE id=?",
                    ts(clock.instant()),
                    claim.attemptId());
            jdbc.update(
                    "UPDATE topic_generation_jobs SET status='CANCELLED',lease_token=NULL,completed_at=?,failure_stage='DB_SAVE',failure_code='TOPIC_CHANGED' WHERE topic_id=?",
                    ts(clock.instant()),
                    claim.topicId());
            budget.release(claim.attemptId());
            return false;
        }
        // Rule/Reviewer의 PASS 증거를 같은 트랜잭션에서 확인합니다. 초안은 Letter가 아닙니다.
        String evidence = jdbc.queryForObject(
                "SELECT (review->>'passed') FROM generation_attempts WHERE id=? AND draft IS NOT NULL AND rule_issues='[]'::jsonb",
                String.class,
                claim.attemptId());
        Draft stored = GenerationJson.draft(tree(jdbc.queryForObject(
                "SELECT draft::text FROM generation_attempts WHERE id=?", String.class, claim.attemptId())));
        if (!stored.equals(draft)) throw new GenerationFailure("VALIDATION_DRAFT_CHANGED", false);
        if (!"true".equals(evidence)) throw new GenerationFailure("VALIDATION_NOT_PASSED", false);
        var letter = curriculum.publish(claim.topicId(), draft.title(), draft.markdown());
        letters.flush();
        jdbc.update(
                "UPDATE generation_attempts SET status='PASSED',completed_at=? WHERE id=?",
                ts(clock.instant()),
                claim.attemptId());
        jdbc.update(
                "UPDATE topic_generation_jobs SET status='SUCCEEDED',lease_token=NULL,completed_at=?,letter_id=?,retry_at=NULL,failure_stage=NULL,failure_code=NULL WHERE topic_id=?",
                ts(clock.instant()),
                letter.getId(),
                claim.topicId());
        budget.release(claim.attemptId());
        return true;
    }

    public void fail(Claim claim, String stage, GenerationFailure failure) {
        var topic = topics.lockById(claim.topicId()).orElseThrow();
        if (!owner(claim)) return;
        jdbc.update(
                "UPDATE generation_attempts SET status='FAILED',completed_at=?,failure_stage=?,failure_code=? WHERE id=?",
                ts(clock.instant()),
                stage,
                failure.getMessage(),
                claim.attemptId());
        jdbc.update(
                "UPDATE generation_calls SET status='FAILED',failure_code=? WHERE attempt_id=? AND role=?",
                failure.getMessage(),
                claim.attemptId(),
                stage);
        failJob(topic, job(claim.topicId()), stage, failure, clock.instant());
        budget.release(claim.attemptId());
        if (failure.getMessage().equals("LLM_RATE_LIMIT"))
            jdbc.update(
                    "INSERT INTO generation_provider_limits(provider,retry_at) VALUES(?,?) ON CONFLICT(provider) DO UPDATE SET retry_at=GREATEST(generation_provider_limits.retry_at,EXCLUDED.retry_at)",
                    provider.name(),
                    ts(clock.instant().plus(failure.retryAfter())));
    }

    private void failJob(Topic topic, Map<String, Object> row, String stage, GenerationFailure failure, Instant now) {
        int attempts = ((Number) row.get("attempt_count")).intValue();
        boolean defer = attempts >= 4 || !failure.retryable();
        if (defer && topic.getStatus() == TopicStatus.PENDING) topic.defer();
        Duration backoff = defer
                ? Duration.ofHours(24)
                : switch (attempts) {
                    case 1 -> Duration.ofMinutes(1);
                    case 2 -> Duration.ofMinutes(5);
                    default -> Duration.ofMinutes(30);
                };
        if (failure.retryAfter().compareTo(backoff) > 0) backoff = failure.retryAfter();
        jdbc.update(
                "UPDATE topic_generation_jobs SET status=?,lease_token=NULL,completed_at=?,retry_at=?,failure_stage=?,failure_code=? WHERE topic_id=?",
                defer ? "DEFERRED" : "WAITING",
                ts(now),
                ts(now.plus(backoff)),
                stage,
                failure.getMessage(),
                topic.getId());
    }

    private boolean owner(Claim claim) {
        topics.lockById(claim.topicId()).orElseThrow();
        return jdbc.queryForObject(
                        "SELECT count(*) FROM topic_generation_jobs WHERE topic_id=? AND status='PROCESSING' AND lease_token=? AND started_at>?",
                        Integer.class,
                        claim.topicId(),
                        claim.attemptId(),
                        ts(clock.instant().minus(Duration.ofMinutes(10))))
                == 1;
    }

    private Optional<Instant> cooldown() {
        return jdbc
                .queryForList(
                        "SELECT retry_at FROM generation_provider_limits WHERE provider=?",
                        Timestamp.class,
                        provider.name())
                .stream()
                .findFirst()
                .map(Timestamp::toInstant);
    }

    private Map<String, Object> job(UUID topicId) {
        return jdbc.queryForMap("SELECT * FROM topic_generation_jobs WHERE topic_id=?", topicId);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> view(UUID topicId) {
        var topic = topics.findById(topicId).orElseThrow(() -> new GenerationFailure("TOPIC_NOT_FOUND", false));
        var rows = jdbc.queryForList("SELECT * FROM topic_generation_jobs WHERE topic_id=?", topicId);
        var result = new LinkedHashMap<String, Object>();
        result.put("topicId", topicId);
        result.put("topicStatus", topic.getStatus().name());
        result.put("job", rows.isEmpty() ? Map.of("status", "NOT_STARTED") : rows.getFirst());
        var history =
                jdbc.queryForList("SELECT * FROM generation_attempts WHERE topic_id=? ORDER BY cycle,attempt", topicId);
        history.forEach(row -> {
            for (String key : List.of("draft", "review", "rule_issues", "research"))
                if (row.get(key) != null) row.put(key, tree(row.get(key).toString()));
        });
        result.put("attempts", history);
        result.put(
                "calls",
                jdbc.queryForList(
                        "SELECT c.* FROM generation_calls c JOIN generation_attempts a ON c.attempt_id=a.id WHERE a.topic_id=? ORDER BY c.created_at,c.role",
                        topicId));
        result.put(
                "sources",
                jdbc.queryForList(
                        "SELECT s.attempt_id,s.url,s.title,s.kind,s.fetched_at,s.content_sha256,s.failure_code FROM generation_sources s JOIN generation_attempts a ON s.attempt_id=a.id WHERE a.topic_id=? ORDER BY a.cycle,a.attempt,s.url",
                        topicId));
        return result;
    }

    public record PublishedAttempt(long sortOrder, int cycle, int attempt, Instant completedAt) {}

    @Transactional(readOnly = true)
    public PublishedAttempt publishedAttempt(Claim claim) {
        return jdbc.queryForObject(
                "SELECT t.sort_order,a.cycle,a.attempt,a.completed_at FROM generation_attempts a JOIN topics t ON t.id=a.topic_id WHERE a.id=? AND a.status='PASSED'",
                (rs, n) -> new PublishedAttempt(rs.getLong(1), rs.getInt(2), rs.getInt(3), at(rs.getTimestamp(4))),
                claim.attemptId());
    }

    @Transactional(readOnly = true)
    public Map<String, Object> revision(UUID topicId) {
        var rows = jdbc.queryForList(
                "SELECT r.id,r.letter_id,r.revision,r.title,r.content_markdown FROM letter_revisions r JOIN letters l ON r.letter_id=l.id WHERE l.topic_id=? ORDER BY r.revision DESC LIMIT 1",
                topicId);
        if (rows.isEmpty()) throw new GenerationFailure("REVISION_NOT_AVAILABLE", false);
        return rows.getFirst();
    }

    private JsonNode tree(String value) {
        try {
            return json.readTree(value);
        } catch (Exception exception) {
            throw new IllegalStateException("Invalid stored generation JSON");
        }
    }

    private Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    private Instant at(Object value) {
        return value == null ? null : ((Timestamp) value).toInstant();
    }
}

package dev.csletter.generation;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.csletter.curriculum.*;
import java.sql.Timestamp;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

/** Fake/Fixture로 v2 선택·DB 기록·공개 경계를 확인합니다. 모델의 의미 판단 검증은 아닙니다. */
@SpringBootTest(
        properties = {
            "csletter.generation.provider=fake",
            "csletter.generation.writer-prompt-version=writer-v2",
            "csletter.generation.reviewer-prompt-version=reviewer-v2"
        })
@ActiveProfiles("test")
@Testcontainers
@Import(GenerationIntegrationTest.Config.class)
class PromptV2IntegrationTest {
    @Container
    static final PostgreSQLContainer<?> PG =
            new PostgreSQLContainer<>("postgres:17").withDatabaseName("csletter_prompt_v2_test");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", PG::getJdbcUrl);
        registry.add("spring.datasource.username", PG::getUsername);
        registry.add("spring.datasource.password", PG::getPassword);
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TopicRepository topics;

    @Autowired
    LetterRepository letters;

    @Autowired
    LetterRevisionRepository revisions;

    @Autowired
    GenerationStore store;

    @Autowired
    LetterGenerationService generation;

    @Autowired
    GenerationIntegrationTest.ScriptedLlm llm;

    @Autowired
    GenerationIntegrationTest.TestClock clock;

    @Autowired
    ObjectMapper json;

    UUID topicId;

    @BeforeEach
    void prepare() {
        // 이 클래스의 전용 임시 DB에만 적용합니다.
        jdbc.execute("TRUNCATE topics CASCADE");
        clock.now.set(GenerationIntegrationTest.NOW);
        llm.reset();
        var topic = topics.saveAndFlush(new Topic("Java·JVM", "Deque와 Queue, Stack의 차이는 무엇인가요?", 1000));
        topicId = topic.getId();
        store.addSource(topicId, DevelopmentGenerationFixture.SOURCE, "deque-v1");
    }

    @Test
    void v2PublishesOnceAndPersistsBothPromptVersionsWithoutPaidQuotaOrMail() throws Exception {
        generation.generate(topicId);
        generation.generate(topicId);
        assertThat(jdbc.queryForObject("SELECT status FROM topic_generation_jobs", String.class))
                .isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForList("SELECT prompt_version FROM generation_calls ORDER BY role", String.class))
                .containsExactly("reviewer-v2", "writer-v2");
        assertThat(llm.calls)
                .extracting(LlmProvider.Request::system)
                .containsExactly(LetterWriter.prompt("writer-v2"), LetterWriter.prompt("reviewer-v2"));
        var letter = letters.findByTopicId(topicId).orElseThrow();
        assertThat(letter.getStatus()).isEqualTo(LetterStatus.ACTIVE);
        assertThat(revisions
                        .findFirstByLetterIdOrderByRevisionDesc(letter.getId())
                        .orElseThrow()
                        .getRevision())
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM generation_attempts", Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM llm_daily_usage", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM letter_deliveries", Integer.class))
                .isZero();
        assertThat(llm.calls).hasSize(2);
    }

    @Test
    void materialReviewerIssueKeepsBackoffAndFeedsNextV2Writer() throws Exception {
        String correction = "내부 동작 절: Deque 계약과 구현체의 동시성 조건을 구분해야 잘못된 공유 대기열 선택을 피할 수 있습니다. 제공 자료에 맞춰 이 조건을 명시하세요.";
        llm.handler = request -> request.role().equals("REVIEWER")
                ? new LlmProvider.Response(
                        json.createObjectNode()
                                .put("passed", false)
                                .set(
                                        "issues",
                                        json.valueToTree(
                                                List.of(Map.of("type", "MISSING_CONCEPT", "description", correction))))
                                .toString(),
                        request.model(),
                        null,
                        null,
                        null,
                        "completed")
                : llm.original(request);
        generation.generate(topicId);
        generation.generate(topicId);
        assertThat(llm.calls).hasSize(2);
        assertThat(letters.count()).isZero();
        assertThat(jdbc.queryForObject("SELECT failure_code FROM topic_generation_jobs", String.class))
                .isEqualTo("REVIEW_REJECTED");
        clock.now.set(jdbc.queryForObject("SELECT retry_at FROM topic_generation_jobs", Timestamp.class)
                .toInstant());
        llm.handler = llm::original;
        generation.generate(topicId);
        assertThat(json.readTree(llm.calls.get(2).input())
                        .at("/previous_feedback/issues/0/description")
                        .asText())
                .isEqualTo(correction);
        assertThat(llm.calls)
                .extracting(LlmProvider.Request::promptVersion)
                .containsExactly("writer-v2", "reviewer-v2", "writer-v2", "reviewer-v2");
        assertThat(jdbc.queryForObject("SELECT attempt_count FROM topic_generation_jobs", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT status FROM topic_generation_jobs", String.class))
                .isEqualTo("SUCCEEDED");
    }

    @Test
    void passingV2ReviewerCannotBypassExistingRuleValidator() {
        llm.handler = request -> {
            var response = llm.original(request);
            if (!request.role().equals("WRITER")) return response;
            var draft = (ObjectNode) GenerationJson.parse(response.text());
            draft.put("markdown", draft.path("markdown").asText() + "\n<script>unsafe</script>");
            return new LlmProvider.Response(
                    draft.toString(),
                    response.model(),
                    response.responseId(),
                    response.requestId(),
                    response.usage(),
                    response.status());
        };
        generation.generate(topicId);
        assertThat(jdbc.queryForObject("SELECT failure_stage FROM topic_generation_jobs", String.class))
                .isEqualTo("RULE");
        assertThat(jdbc.queryForObject("SELECT failure_code FROM topic_generation_jobs", String.class))
                .isEqualTo("RULE_REJECTED");
        assertThat(jdbc.queryForObject("SELECT review->>'passed' FROM generation_attempts", String.class))
                .isEqualTo("true");
        assertThat(letters.count()).isZero();
    }
}

package dev.csletter.generation;

import static org.assertj.core.api.Assertions.*;

import dev.csletter.curriculum.*;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;

/** 유료 실제 호출: 기본 test에서 제외됩니다. 별도 liveLlmTest와 명시적 환경변수가 모두 필요합니다. */
@SpringBootTest
@ActiveProfiles("live-generation")
@Testcontainers
@Tag("live-llm")
@EnabledIfEnvironmentVariable(named = "CSLETTER_RUN_LIVE_LLM", matches = "true")
class LiveGenerationIntegrationTest {
    @Container
    static PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:17").withDatabaseName("csletter_live_llm_test");

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("csletter.auth.base-url", () -> "http://localhost");
        registry.add("csletter.generation.provider", () -> "openai");
        // 기존 2회 호출 Prompt 비교는 HTTP 모드를 유지합니다. web 조사는 명시적으로 선택합니다.
        registry.add(
                "csletter.generation.research.mode", () -> System.getenv().getOrDefault("LETTER_SOURCE_MODE", "http"));
        registry.add("csletter.generation.api-key", () -> required("OPENAI_API_KEY"));
        registry.add("csletter.generation.writer-model", () -> required("LETTER_WRITER_MODEL"));
        registry.add("csletter.generation.reviewer-model", () -> required("LETTER_REVIEWER_MODEL"));
    }

    static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank())
            throw new IllegalArgumentException("Required live test environment variable: " + name);
        return value;
    }

    @Autowired
    TopicRepository topics;

    @Autowired
    GenerationStore store;

    @Autowired
    LetterGenerationService service;

    @Autowired
    LetterRepository letters;

    @Test
    void retrieveRealOfficialSourceAndGenerateWithExplicitlyEnabledOpenAi() throws Throwable {
        String question = System.getenv().getOrDefault("LETTER_TEST_QUESTION", "Deque와 Queue, Stack의 차이는 무엇인가요?");
        String category = System.getenv().getOrDefault("LETTER_TEST_CATEGORY", "Java·JVM");
        String seedUrl = System.getenv().getOrDefault("LETTER_TEST_SOURCE_URL", DevelopmentGenerationFixture.SOURCE);
        UUID[] topicId = new UUID[1];
        new LiveLlmReport(Path.of("build/reports/live-llm"))
                .run(
                        question,
                        required("LETTER_WRITER_MODEL"),
                        required("LETTER_REVIEWER_MODEL"),
                        () -> {
                            var topic = topics.saveAndFlush(new Topic(category, question, 1000));
                            topicId[0] = topic.getId();
                            store.addSource(topic.getId(), seedUrl, null);
                            var result = service.generate(topic.getId());
                            assertThat(result.toString())
                                    .as("Inspect stored failure codes if real model/source validation fails")
                                    .contains("SUCCEEDED");
                            assertThat(letters.findByTopicId(topic.getId())
                                            .orElseThrow()
                                            .getStatus())
                                    .isEqualTo(LetterStatus.ACTIVE);
                        },
                        () -> store.view(topicId[0]),
                        () -> store.revision(topicId[0]));
    }
}

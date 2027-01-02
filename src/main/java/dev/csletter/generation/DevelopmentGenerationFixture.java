package dev.csletter.generation;

import dev.csletter.auth.UserPrincipal;
import dev.csletter.curriculum.*;
import dev.csletter.user.UserRepository;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("(local | test) & !prod")
@Transactional
public class DevelopmentGenerationFixture {
    public static final String SOURCE =
            "https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Deque.html";
    private final UserRepository users;
    private final TopicRepository topics;
    private final GenerationStore store;
    private final LlmProvider provider;
    private final JdbcTemplate jdbc;

    public DevelopmentGenerationFixture(
            UserRepository users,
            TopicRepository topics,
            GenerationStore store,
            LlmProvider provider,
            JdbcTemplate jdbc) {
        this.users = users;
        this.topics = topics;
        this.store = store;
        this.provider = provider;
        this.jdbc = jdbc;
    }

    public List<UUID> create(UserPrincipal principal) {
        identity(principal);
        users.lockById(principal.userId()).orElseThrow();
        var existing = ids();
        if (!existing.isEmpty()) return existing;
        Long maximum = jdbc.queryForObject("SELECT COALESCE(max(sort_order),0) FROM topics", Long.class);
        long start = Math.addExact(maximum, 1000);
        var a = topics.saveAndFlush(new Topic("Java·JVM", "스택과 큐를 Deque로 구현할 수 있나요?", start));
        var b = topics.saveAndFlush(
                new Topic("Java·JVM", "Deque의 예외 반환과 특별한 값 반환 방식은 어떻게 다른가요?", Math.addExact(start, 1000)));
        for (var topic : List.of(a, b)) {
            jdbc.update(
                    "INSERT INTO development_generation_topics(topic_id,fixture_key) VALUES(?,?)",
                    topic.getId(),
                    topic.getId().equals(a.getId()) ? "deque-a" : "deque-b");
            store.addSource(topic.getId(), SOURCE, "deque-v1");
        }
        return ids();
    }

    public void require(UserPrincipal principal, UUID topicId) {
        identity(principal);
        if (topicId != null && !ids().contains(topicId)) throw new GenerationFailure("DEVELOPMENT_TOPIC_ONLY", false);
    }

    public List<UUID> ids() {
        return jdbc.queryForList("SELECT topic_id FROM development_generation_topics ORDER BY fixture_key", UUID.class);
    }

    private void identity(UserPrincipal principal) {
        if (!provider.name().equals("fake") || !"csletter-demo@example.com".equals(principal.email()))
            throw new GenerationFailure("DEVELOPMENT_GENERATION_ONLY", false);
    }
}

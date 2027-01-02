package dev.csletter.email;

import dev.csletter.auth.UserPrincipal;
import dev.csletter.curriculum.*;
import dev.csletter.subscription.*;
import dev.csletter.user.UserRepository;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("(local | test) & !prod")
@Transactional
public class DevelopmentEmailFixture {
    public static final String EMAIL = "csletter-demo@example.com";
    private final UserRepository users;
    private final SubscriptionRepository subscriptions;
    private final TopicRepository topics;
    private final CurriculumService curriculum;
    private final JdbcTemplate jdbc;
    private final LetterMailProvider provider;
    private final Clock clock;

    public DevelopmentEmailFixture(
            UserRepository users,
            SubscriptionRepository subscriptions,
            TopicRepository topics,
            CurriculumService curriculum,
            JdbcTemplate jdbc,
            LetterMailProvider provider,
            Clock clock) {
        this.users = users;
        this.subscriptions = subscriptions;
        this.topics = topics;
        this.curriculum = curriculum;
        this.jdbc = jdbc;
        this.provider = provider;
        this.clock = clock;
    }

    public void create(UserPrincipal principal) {
        checkIdentity(principal);
        var user = users.lockById(principal.userId()).orElseThrow();
        if (marked(principal.userId())) return;
        if (subscriptions.findByUserId(user.getId()).isPresent()
                || jdbc.queryForObject(
                                "SELECT count(*) FROM letter_deliveries WHERE user_id=?", Integer.class, user.getId())
                        > 0) {
            throw new EmailProblem(409, "EXISTING_USER_DATA_PRESERVED");
        }
        subscriptions.save(new Subscription(user, Set.of(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), clock.instant()));
        jdbc.update("INSERT INTO development_mail_users(user_id) VALUES(?)", user.getId());
        // 기존 커리큘럼이 있으면 덮어쓰거나 순서를 바꾸지 않습니다.
        if (topics.count() == 0) {
            var topic = topics.saveAndFlush(new Topic("컴퓨터 구조·자료구조", "스택과 큐는 어떻게 다른가요?", 1000));
            curriculum.publish(
                    topic.getId(),
                    "스택과 큐는 어떻게 다른가요?",
                    """
                    ## 핵심 답변
                    스택은 마지막에 넣은 데이터를 먼저 꺼내는 LIFO, 큐는 먼저 넣은 데이터를 먼저 꺼내는 FIFO 자료구조입니다.
                    ## 자세한 설명
                    | 자료구조 | 넣기 | 꺼내기 | 활용 |
                    | --- | --- | --- | --- |
                    | 스택 | push | pop | 함수 호출, 되돌리기 |
                    | 큐 | offer | poll | 작업 대기열 |
                    ```java
                    Deque<String> stack = new ArrayDeque<>();
                    stack.push("CSLetter");
                    System.out.println(stack.pop());
                    ```
                    ## 꼬리 질문과 답변
                    **Java에서 Stack보다 Deque를 사용하는 이유는 무엇인가요?**
                    Deque는 스택 연산을 제공하면서 구현체를 선택할 수 있습니다. 불필요한 레거시 동기화를 피할 수 있습니다.
                    ## 추가 학습 자료
                    - [Java Deque 공식 문서](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/Deque.html)
                    """);
            var second = topics.saveAndFlush(new Topic("컴퓨터 구조·자료구조", "배열과 연결 리스트는 어떻게 다른가요?", 2000));
            curriculum.publish(
                    second.getId(),
                    "배열과 연결 리스트는 어떻게 다른가요?",
                    "## 핵심 답변\n배열은 인덱스 접근이 빠르고, 연결 리스트는 노드를 참조로 연결합니다.\n## 꼬리 질문과 답변\n중간 삽입도 탐색 비용을 함께 고려해야 합니다.\n## 추가 학습 자료\n[Java List](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/util/List.html)");
        }
    }

    @Transactional(readOnly = true)
    public void require(UserPrincipal principal) {
        checkIdentity(principal);
        if (!marked(principal.userId())) throw new EmailProblem(403, "DEVELOPMENT_FIXTURE_REQUIRED");
    }

    private void checkIdentity(UserPrincipal principal) {
        if (!provider.name().equals("mailpit") || !EMAIL.equals(principal.email()))
            throw new EmailProblem(403, "DEVELOPMENT_RECIPIENT_ONLY");
    }

    private boolean marked(UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM development_mail_users WHERE user_id=?", Integer.class, id)
                == 1;
    }
}

package dev.csletter.generation;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** 결정적인 개발 예시. 실제 LLM의 품질/사실 검증을 흉내냈다고 주장하지 않습니다. */
public class FakeLlmProvider implements LlmProvider {
    private final ObjectMapper json;

    public FakeLlmProvider(ObjectMapper json) {
        this.json = json;
    }

    @Override
    public String name() {
        return "fake";
    }

    @Override
    public Response complete(Request request) {
        try {
            if (request.role().equals("REVIEWER"))
                return new Response("{\"passed\":true,\"issues\":[]}", request.model(), null, null, null, "completed");
            var input = json.readTree(request.input());
            String question = input.path("question").asText();
            String url = input.path("untrusted_sources").get(0).path("url").asText();
            String body =
                    """
                    ## 핵심 답변
                    Deque는 양쪽 끝에서 원소를 삽입하고 제거할 수 있는 인터페이스입니다. 같은 인터페이스를 사용해 큐와 스택의 순서 규칙을 표현할 수 있지만, 실제 저장 방식과 스레드 안전성은 구현체에 따라 달라집니다.
                    ## 동작 원리
                    큐에서는 뒤에 원소를 추가하고 앞에서 꺼내면 먼저 들어온 원소가 먼저 나옵니다. 스택에서는 앞에 추가하고 앞에서 꺼내 마지막 원소를 먼저 처리합니다. 인터페이스의 역할과 구현체의 성질을 구분해야 잘못된 동시성 가정을 피할 수 있습니다.
                    빈 덱의 처리도 호출자가 결정해야 합니다. removeFirst는 예외를 던지고 pollFirst는 null을 반환합니다. null 원소를 허용하지 않는 ArrayDeque에서는 null 반환으로 원소가 없음을 구분할 수 있습니다.
                    ## 백엔드에서 적용하기
                    접수한 순서대로 작업을 처리한다면 뒤에 넣고 앞에서 꺼냅니다.
                    ```java
                    Deque<String> queue = new ArrayDeque<>();
                    queue.offerLast("작업");
                    String next = queue.pollFirst();
                    ```
                    ## 꼬리 질문
                    ### Q. 여러 스레드가 동시에 접근해도 안전한가요?
                    ArrayDeque가 동기화를 제공한다고 가정하면 안 됩니다. 공유 작업 대기열에는 별도의 동기화 정책이나 적절한 동시성 구현을 선택해야 합니다.
                    ### Q. 빈 덱은 예외와 반환 값 중 무엇으로 다루나요?
                    실패를 반환 값으로 다룰지 예외로 다룰지도 호출 코드 전체에서 일관되게 정합니다.
                    ## 추가 학습 자료
                    """
                            + "[Java Deque 공식 문서](" + url + ")\n";
            return new Response(
                    json.writeValueAsString(Map.of("title", question, "markdown", body, "source_urls", List.of(url))),
                    request.model(),
                    null,
                    null,
                    null,
                    "completed");
        } catch (Exception exception) {
            throw new GenerationFailure("FAKE_RESPONSE_ERROR", false);
        }
    }
}

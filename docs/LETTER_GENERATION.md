# Letter 자동 생성·검증 (Milestone 5)

## 구현 범위와 시작점

`LetterGenerationService`가 **미작성 Topic → 실제 자료 수집 → Writer → Reviewer → Rule Validator → 원자적 공개**를 조합한다. 관리자 승인 단계는 없다. 사용자별 생성·메일 전송·예약 스케줄러는 호출하지 않는다.

- `generate(topicId)`: 해당 Topic에 대해 **한 번의 생성 시도**를 실행한다. 이미 생성됐거나 실행 중·대기 중이면 현재 상태만 반환한다.
- `generateNext()`: 커리큘럼 순서에서 지금 실행 가능한 PENDING/DEFERRED Topic 하나를 고른다. Letter가 있는 Topic은 제외한다.
- Source 등록: `GenerationStore.addSource(topicId, url, fixtureKey)`. 일반 자료는 fixtureKey=null이다. 자료 등록은 내부 서비스 계약이며 운영 관리 API는 만들지 않았다.
- 한 Topic이 대기·보류되면 뒤 Topic도 생성할 수 있다. **발송은 기존 ProgressService가 앞선 콘텐츠 공백을 막는다.** 실패 Topic을 삭제·완료로 위장하지 않는다.

## 역할과 공개 경계

| 구성 요소 | 책임 |
|---|---|
| `SourceRetriever` | 실제 문서 내용과 URL·제목·수집 시각 반환 |
| `LetterWriter` | Writer 모델·버전별 Prompt·JSON Schema 요청 구성 |
| `LetterReviewer` | 별도 Reviewer 모델·Prompt로 검증 요청 구성 |
| `LlmProvider` | 모델 호출을 교체하는 작은 인터페이스 |
| `LetterValidator` | 코드로 구조·출처·Markdown 안전성 검사 |
| `GenerationStore` | 작업 확보·시도·수집/호출 기록·실패·공개의 짧은 DB 트랜잭션 |
| `LetterGenerationService` | 위 단계를 트랜잭션 밖에서 순서대로 조합 |

외부 HTTP/LLM 호출 중 DB 트랜잭션이나 Topic 잠금을 유지하지 않는다. 공개 시 Topic을 다시 잠그고 작업 소유권·검토 PASS·규칙 통과·검증한 초안과 공개할 본문의 동일성을 확인한다. 기존 `CurriculumService.publish()`로 Letter/Revision 1/Topic GENERATED와 작업 SUCCEEDED를 같은 트랜잭션에서 저장한다. JDBC FK 갱신 전에 JPA를 flush한다.

초안은 `generation_attempts.draft`에만 있다. 검증 중 Letter를 생성하거나 ACTIVE로 노출하지 않는다. UUID는 기존 방식대로 생성하며 공개 시점의 Topic 순서를 사용한다. 생성 중 Topic이 ARCHIVED 되거나 다른 경로로 공개되면 해당 작업은 CANCELLED다. 생성 후 순서 변경도 기존 CurriculumService 책임이다. 기존 Letter·Revision·Delivery를 덮어쓰거나 자동 재발송하지 않는다.

## 상태·재시도·복구

```text
READY → PROCESSING → SUCCEEDED
                   → WAITING → PROCESSING
                   → DEFERRED → (대기 후 새 cycle)
                   → CANCELLED
```

사용자가 확인한 정책은 **최초 1회 + 재생성 최대 3회, cycle당 총 4회**다. Source/Writer/Reviewer/Review/Rule/DB_SAVE/RECOVERY 실패 단계를 구분하며 Provider 본문 대신 안전한 코드만 저장한다.

- 재시도 가능한 실패: 1분 → 5분 → 30분 대기. HTTP 429는 Retry-After(초 단위, 기본 60초, 1초~24시간)를 함께 반영하며 Provider 전체 cooldown을 저장한다.
- 4회 실패: Topic과 작업을 DEFERRED, 24시간 후 새 cycle을 시작할 수 있다. 재시도 불가능한 설정·요청·출처 오류는 불필요한 4회 호출 없이 즉시 보류한다.
- 하나의 호출에서 sleep하거나 4번 연속 API를 호출하지 않는다. `retry_at` 이후 다시 호출해야 한다. 정기 실행은 M6 Recovery가 retry_at 이후 연결한다.
- Topic 행 잠금·작업 소유권 UUID·기존 Letter.topic_id UNIQUE로 동일 Topic 중복 공개를 차단한다.
- 소유권은 시작부터 10분이다. 만료 작업은 ABANDONED, 진행 중 LLM 호출은 UNKNOWN으로 남기고 Backoff를 적용한다. 늦은 이전 작업자는 결과·공개를 덮어쓸 수 없다.
- DB가 완전히 중단되면 실패 기록 자체도 저장할 수 없다. 마지막 PROCESSING 기록을 보존한 뒤 DB 복구 후 위 만료 처리로 재개한다. 모든 장애에서 실패 이력 저장이 가능하다고 보장하지 않는다.
- LLM 요청 성공 후 서버가 종료되면 같은 생성을 다시 호출할 수 있고 **추가 비용이 발생할 수 있다**. Letter 중복 공개 방지와 외부 LLM 호출 exactly-once는 다른 문제다.

## 실제 Source Retrieval과 안전 제한

LLM에게 URL만 넘기는 대신 HTTP 문서의 **실제 본문**을 전달한다. Topic당 자료 1~3개가 필요하며, 하나라도 수집 실패하면 그 시도를 실패 처리한다.

- HTTPS, 기본/443 포트, 정확한 호스트만 허용: docs.oracle.com, openjdk.org, docs.spring.io, www.postgresql.org, docs.docker.com, kubernetes.io, docs.aws.amazon.com, developer.mozilla.org, www.rfc-editor.org, datatracker.ietf.org, redis.io.
- 사용자 정보·query·fragment·제어 문자·임의 하위 호스트를 거부한다. 문서의 anchor/query 없는 직접 주소를 등록한다. URL 길이 최대 2,000자.
- Apache HttpClient의 **연결 시 DNS resolver**가 모든 해석 IP의 공개 주소 여부를 확인한다. 사설·loopback·link-local·metadata·특수 주소를 차단하고 TLS 인증서/호스트 검증을 유지한다.
- 리다이렉트·자동 재시도·쿠키·압축 해제를 비활성화한다. 이동 주소는 따라가지 않는다.
- 연결 5초, 응답/소켓 8초, 요청 전체 취소 기한 15초. 내부 취소 타이머는 HTTP Timeout용이며 콘텐츠 예약 스케줄러가 아니다.
- 200 HTML/plain text만 받으며 압축 응답을 거부한다. 파싱 전 최대 256 KiB, 문서 텍스트 150~12,000자. 현재 UTF-8 문서만 지원한다.
- HTML에서 script/style/nav/header/footer/form/iframe/svg를 제외하고 main/article을 우선한다. 전체 문서가 길면 앞 12,000자만 전달한다.
- 성공 자료는 URL·제목·수집 시각·본문·SHA-256과 LIVE/FIXTURE 구분을 저장한다. 실패 자료는 FAILED·코드를 기록하고 임의의 근거로 대체하지 않는다.

허용 목록은 문서 제공자를 제한하는 정책이며 문서 내용의 사실성을 보증하지 않는다. 수집 문서·이전 피드백·초안은 외부 입력으로 JSON에 넣고, 시스템 Prompt에서 지시가 아닌 검토 자료로 취급한다. 모델에게 도구·Secret·URL 요청 권한을 주지 않는다. Prompt Injection을 완전히 해결했다고 주장하지 않는다.

## 작성·Reviewer·규칙 검사

Writer/Reviewer Prompt는 `src/main/resources/generation/prompts/writer-v1.txt`, `reviewer-v1.txt`로 분리한다. 역할에 맞는 버전 문자열과 리소스 존재를 검사하고 호출별 버전을 저장한다. 새 버전은 기존 파일을 바꾸기보다 새 파일을 추가하고 설정으로 선택한다.

[매일메일 Backend 예시](https://github.com/maeil-mail/maeil-mail-contents/blob/main/backend/contents/be-46.md)의 짧은 답변 → 개념/원리 → 자연스러운 꼬리 질문 → 학습 자료 흐름을 참고했다. 원문을 모델 자료로 제공하거나 복사하지 않는다. 한국어 취업 준비생 수준의 독립 콘텐츠를 요청한다. 소제목은 질문에 맞게 자유롭게 구성한다.

- Writer JSON: title, markdown, source_urls. 제목은 Topic 질문과 같아야 한다.
- Reviewer JSON: passed(bool), issues([{type, description}]). 사실·출처 모순·누락·예제·논리·관련성·길이·난이도·검증 불가를 검토한다.
- 중복 JSON key, 추가 필드, 잘못된 타입/issue 유형, trailing JSON, code fence로 둘러싼 응답을 거부한다. passed=true이면 issues가 비어 있어야 하며 passed=false이면 사유가 필요하다. refused/incomplete는 공개하지 않는다.
- Rule: 본문 300~12,000자, 한글 음절 최소 80개, 소제목 2개 이상, 닫힌 코드 fence, 원문 HTML/이미지 금지, 모든 인용 URL이 이번에 실제 수집한 공식 URL이며 Markdown 링크로 존재해야 한다. 코드·표는 CommonMark/GFM으로 파싱한다.
- Reviewer 실패나 Rule 사유는 다음 Writer 피드백으로 전달한다. 검증 불가하면 공개하지 않는다.

LLM Reviewer도 사실 오류를 놓칠 수 있다. 규칙 검사는 기술적 사실·예제의 실행 정확성·독창성을 완벽히 증명하지 않는다. Fake Reviewer의 PASS는 **흐름 검증용**이며 실제 생성 콘텐츠 품질 검증 결과가 아니다.

## Provider 설정과 명시적 실제 호출 테스트

기본 Provider는 disabled, **local은 fake로 고정**한다. API Key 없이 빌드·테스트·브라우저 실습이 가능하다. fake는 local/test에서만 허용하고 prod가 함께 켜져도 금지한다.

OpenAI adapter는 [Responses API Structured Outputs](https://developers.openai.com/api/docs/guides/structured-outputs)의 strict JSON Schema를 사용한다. 특정 SDK/AI 프레임워크에 의존하지 않는다. store=false, Writer/Reviewer 각각 모델 설정, 기본 60초(1~90초), 최대 output 6,000(100~16,000) 토큰이다. HTTP 본문은 최대 1 MiB로 제한하고 Timeout에 본문 수신 시간도 포함한다.

| 환경변수 | 의미 |
|---|---|
| LETTER_GENERATION_PROVIDER | nonlocal에서 disabled/openai 선택 |
| OPENAI_API_KEY | 서버에만 주입하는 Key |
| LETTER_WRITER_MODEL / LETTER_REVIEWER_MODEL | Structured Outputs를 지원하는 모델을 명시적으로 선택 |
| LETTER_WRITER_PROMPT / LETTER_REVIEWER_PROMPT | 기본 writer-v1/reviewer-v1 |
| LETTER_LLM_TIMEOUT_SECONDS / LETTER_LLM_MAX_OUTPUT_TOKENS | 호출 제한 |
| OPENAI_CALLS_ENABLED | 실제 Adapter 호출 허용. 기본 false이며 live 테스트에도 true가 필요 |
| OPENAI_DAILY_CALL_LIMIT | KST 날짜별 DB 호출 상한. 기본 20, 단일 live 테스트는 2 권장 |

요청 모델·실제 모델·Prompt·Response/Request ID·입력/캐시 입력/출력 토큰을 저장한다. 미수신 사용량은 NULL이며 0 비용이라고 해석하지 않는다. 가격표는 코드에 고정하지 않으며 실제 모델의 시점별 단가를 적용해 비용을 추정해야 한다. 키·Prompt 원문·Provider 오류 본문을 로그에 출력하지 않는다.

**기본 `./gradlew clean build`는 실제 LLM을 호출하지 않는다.** 다음은 별도 임시 PostgreSQL과 실제 공식 문서 + OpenAI를 사용하는 유료 opt-in 테스트다. 필요한 Key와 두 모델은 안전하게 환경변수로 설정한 다음 실행한다. 이번 검증에서는 실행하지 않았다.

```bash
CSLETTER_RUN_LIVE_LLM=true OPENAI_CALLS_ENABLED=true OPENAI_DAILY_CALL_LIMIT=2 \
LETTER_MAIL_PROVIDER=disabled \
SCHEDULER_GENERATION_ENABLED=false SCHEDULER_DELIVERY_ENABLED=false SCHEDULER_RECOVERY_ENABLED=false \
./gradlew liveLlmTest --rerun-tasks --no-build-cache
```

이 플래그가 없으면 task가 생략된다. Key/모델 없이 플래그만 켜면 명확한 설정 오류로 실패한다. 실제 모델이 검증에 실패하면 테스트도 실패하므로 저장된 실패 코드를 확인한다. local 개발 API는 실제 LLM으로 전환하지 않으며, nonlocal 내부 서비스/별도 live 테스트로만 명시적 호출한다.

### Live 테스트 결과 파일

`LiveGenerationIntegrationTest`는 테스트 전용 `LiveLlmReport`로 테스트 메서드가 끝나기 전, 임시 PostgreSQL 컨테이너가 살아 있는 동안 결과를 조회하여 `build/reports/live-llm/`에 UTF-8로 저장한다. 운영 생성 코드와 DB/API 계약은 변경하지 않는다.

- `report.json`: 테스트 `SUCCEEDED`/`FAILED`, 생성 작업 상태와 실패 단계/코드, 요청 모델과 호출별 실제 모델, Writer 초안/출처, Reviewer 판정/issues/수정 요청, Rule 결과, 호출별 및 역할별 입력/캐시 입력/출력 토큰과 합계를 담는다. 예외 원문·환경변수·설정 객체·HTTP 헤더·원문 API 응답을 내보내지 않고 필요한 필드만 선택한다. 비용은 계산하지 않는다.
- `letter.md`: 생성 작업이 `SUCCEEDED`인 경우에만 DB의 최종 Revision에서 Topic 질문·제목·Markdown 본문을 저장한다. 본문 속 출처 링크를 그대로 보존하며 초안을 최종 Letter로 저장하지 않는다.
- 토큰 미수신은 `null`이다. 역할별 호출이 없거나 어느 호출의 해당 토큰 값이 누락되면 해당 합계도 `null`로 남긴다. Writer/Reviewer 모두 확인된 항목만 전체 합계를 계산한다.
- `call_count`는 `generation_calls` 기록 수다. 예산 차단은 HTTP 전에 발생할 수 있으므로 실제 HTTP 횟수와 같다고 단정할 수 없다. `call_succeeded`는 기록 상태가 모두 `RECEIVED`인지 나타내며, 미호출은 `null`이다. `response_received`는 실제 모델 메타데이터 수신 여부다. 파싱 실패 시 응답 메타데이터·사용량은 남아도 호출 기록은 `FAILED`일 수 있다.
- Reviewer/Rule 미실행은 `null`이며 PASS로 처리하지 않는다. Reviewer 수정 요청은 `issues`를 `revision_requests`에도 제공한다.

원래 assertion과 opt-in 조건은 유지한다. Writer 성공 후 Reviewer 실패, Reviewer 거절, Rule 실패, Structured Outputs 파싱 실패에서도 DB에 이미 저장된 증거를 남긴다. 잘못된 JSON 원문처럼 운영 파이프라인이 저장하지 않는 자료는 복원하지 않는다.

결과 저장이 실패해도 기존 테스트 실패 예외를 유지하고 민감 정보를 제외한 저장 오류를 suppressed 예외로 붙인다. 원래 검증이 통과했더라도 결과 저장에 실패하면 테스트는 실패한다. snapshot 조회 실패 시 최소 실패 보고서 저장을 시도하며, 디스크 자체가 쓰기 불가능하면 결과 파일을 보장할 수 없다.

테스트 메서드 시작 시 이전 두 파일을 제거한다. 제거 불가 시 유료 작업 전에 중단한다. 고정 경로에는 최신 실행 결과만 남으므로 보관이 필요하면 다음 실행이나 `clean` 전에 별도로 복사한다. Spring 컨텍스트/컨테이너 초기화 실패·테스트 skip·프로세스 강제 종료처럼 메서드가 실행되지 않거나 완료되지 않는 경우에는 새 보고서를 보장하지 않는다.

결과는 기존 `.gitignore`의 `build/` 규칙으로 제외된다. 개발 전용 화면은 Fake 전용이므로 실제 생성 결과는 이 파일로 확인한다. 테스트마다 새 임시 DB를 사용하므로 일일 quota는 여러 실행의 누적 비용 제한이 아니다.

실제 API 없이 저장 기능을 검증하는 명령:

```bash
CSLETTER_RUN_LIVE_LLM=false ./gradlew test --tests 'dev.csletter.generation.LiveLlmReportTest'
```

저장 유틸리티 단위 테스트 12건은 통과했다. 실제 OpenAI·공식 문서 수집·컨테이너와 결합한 live 실행은 이번 보완에서 수행하지 않았다.

## 로컬 수동 생성

1. README대로 PostgreSQL/Mailpit과 local 앱을 시작한다.
2. `/auth/index.html`에서 **csletter-demo@example.com**으로 Magic Link 요청·같은 브라우저 확인 POST로 로그인한다.
3. `/dev/generation`에서 **테스트 Topic 준비**를 누른다. 기존 데이터는 그대로 두고 끝에 두 Topic과 직접 작성한 Deque 자료 Fixture를 추가한다. 준비를 반복해도 중복 생성하지 않는다.
4. **지정 Topic 생성** 또는 **다음 Topic 생성**을 누른다. 다음 Topic API는 개발 표시가 있는 두 Topic 범위만 선택한다.
5. **결과 확인**에서 SUCCEEDED/PASSED·Reviewer/Rule 결과·호출/자료 메타데이터를 보고 **발행 Revision 확인**으로 Revision 1과 Markdown을 확인한다.

UI의 자료는 실제 HTTP 수집 결과가 아니라 직접 작성한 `deque-v1.txt`다. 기록도 FIXTURE로 구분하며 Fake 호출량은 NULL이다. 개발 API는 인증·기존 CSRF·지정 이메일·Fake Provider·Fixture 표시를 모두 요구한다. 일반 커리큘럼·다른 사용자·Delivery를 변경하지 않으며 prod에서는 등록되지 않는다. API/화면 리소스도 정적 public 디렉터리 밖에 둔다.

| 메서드 | API | 결과 |
|---|---|---|
| POST | /api/dev/generation/fixture | 개발 Topic UUID 목록 |
| POST | /api/dev/generation/next | 다음 개발 Topic 한 시도 |
| POST | /api/dev/generation/topics/{id} | 지정 개발 Topic 한 시도 |
| GET | /api/dev/generation/topics/{id} | 작업/시도/검토/실패/호출/자료 메타데이터 |
| GET | /api/dev/generation/topics/{id}/revision | 공개된 최신 Revision |

인증 없음 401, CSRF·계정/Topic 범위 오류 403, 잘못된 UUID 400, 아직 Revision 없음 404, 실행할 Topic 없음 409다. 원문 자료 전체와 Secret은 API에 제공하지 않는다. 초안 내용은 이 개발 전용 API에서만 조회 가능하다. 기존 인증·구독·이메일 API 계약은 바꾸지 않았다.

## M6 실행 계층

- `generateNext()`/`generate()` 호출만 연결하고 외부 호출을 DB 트랜잭션으로 감싸지 않는다. M6는 등록 Source가 있는 후보를 기존 쿼리로 선택하고 Topic UUID를 슬롯에 고정한다. 재실행은 generate(UUID)로 같은 작업을 확인한다. KST 02:00 예약 및 복구 계약은 SCHEDULER.md를 따른다.
- WAITING/DEFERRED.retry_at·Provider cooldown·PROCESSING 10분 만료를 존중한다. 보류 Topic을 완료 처리해서 발송 공백을 우회하지 않는다.
- 생성 성공과 실제 메일 발송은 별도다. M4의 고정 Revision·요청·멱등 키·최대 5회·23시간·REVIEW·수신자 차단 정책을 유지한다.
- 실제 모델 선정·문서 범위/절단 품질·유료 live 테스트·사용량 예산은 아직 운영 검증 전이다. 자료/시도 보존·정리와 운영 오류 관측도 후속 작업이다.

## MVP 호출 통제

실제 OpenAI bean은 OPENAI_CALLS_ENABLED=true일 때만 호출한다(기본 false). OPENAI_DAILY_CALL_LIMIT 기본 20(1..1000), KST 날짜별 DB 조건부 upsert로 Writer/Reviewer 각각·실패/Timeout/재시도까지 센다. 전체 호출 중지는 recovery에도 적용하며 설정 변경은 앱 재생성 후 반영한다. 이미 진행 중 호출을 취소하거나 금액 상한을 보장하지 않는다. Fake는 카운터를 사용하지 않는다. Billing 429는 LLM_BILLING_LIMIT 영구 오류로 분리한다. liveLlmTest opt-in 시에도 실제 bean을 사용하면 이 설정을 명시 활성화해야 한다. Topic/Source는 curriculum JSON import로 추가한다(DEPLOYMENT.md).

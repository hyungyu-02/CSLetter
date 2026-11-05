# 아키텍처와 도메인

## 구조와 책임

초기에는 하나의 Spring Boot 애플리케이션과 PostgreSQL로 구성한 Monolith를 사용한다. 도메인별 패키지는 구분하되 미래의 분산화를 위해 인터페이스·메시지 브로커 등을 추가하지 않는다.

| 패키지 | 책임 |
|---|---|
| `common` | UUID·생성 시각과 값 검증 |
| `user` | 계정 이메일·사용자 행 잠금 |
| `subscription` | 본인 구독 API·설정 화면, 상태·선택 요일·KST 예약 판별 |
| `curriculum` | Topic·Letter·Revision, 공개·수정·순서·보관 |
| `delivery` | 사용자 진도·발송 준비, 작업 소유권·재시도·접수·전달 결과 트랜잭션 |
| `email` | Markdown 렌더링·템플릿, Provider adapter, 서명 Webhook·정지 토큰·개발 테스트 화면 |
| `generation` | Topic 자료 수집, Writer/Reviewer 요청, 규칙 검증, 작업 소유권·실패·공개 트랜잭션 |
| `scheduler` | KST 정기 콜백, 슬롯·대상 snapshot, 기존 M4/M5 재시도·복구 호출, 집계 메트릭 |
| `auth` | Spring Security OTT 연동, 지문 토큰·요청 제한, 서버 세션 식별, 개발용 메일 경계 |

Repository는 저장과 조회 쿼리만 담당한다. 여러 도메인을 조합하는 정책과 트랜잭션은 Service가 담당한다. Milestone 2에서 인증 HTTP API와 최소 확인 화면을 추가했다. Milestone 3에서 본인 구독 API와 정적 설정 화면을 추가했다. Milestone 4에서 Resend adapter와 Mailpit 발송·재시도·Webhook을 추가했다. Milestone 5의 생성 파이프라인과 Milestone 6의 예약·복구를 재사용한다. 실제 외부 계정 연결·배포는 후속 범위다.

## 예약 시각과 실행 시각

`prepareDueDelivery(userId, slot)`의 slot은 예정된 KST 평일 08:00을 나타내는 Instant다. 실제 스케줄러가 수초 늦게 실행되더라도 예정 슬롯을 전달한다. `Instant.now()`의 초·밀리초를 곧바로 전달하지 않는다.

선택 요일·ACTIVE 상태·설정 이후 슬롯인지 확인한다. 시작 전 `start()`도 예약 슬롯과 현재 설정을 다시 확인한다. 아직 시작하지 않은 PENDING 작업은 요일 변경이나 정지 시 시작되지 않으며 다음 유효 슬롯에 같은 Delivery를 다시 준비할 수 있다. PROCESSING 작업의 결과 기록은 계속 허용한다.

슬롯 watermark는 단일 인스턴스의 시간순 작업을 가정한다. 과거 슬롯을 나중에 재생하여 누락된 글을 한꺼번에 발송하지 않는다. 재시도 간격·상한·불명 응답의 안전 기한은 M4에서 정한다. M6 실행 계층이 슬롯 이력과 고정 대상 목록으로 연결한다.

## 트랜잭션과 동시성

동시에 두 요청이 같은 사용자의 다음 글을 계산하면 둘 다 같은 글을 고를 수 있다. 이를 막기 위해 `UserRepository.lockById()`의 **DB 비관적 쓰기 잠금**을 사용한다. 한 요청이 사용자 행을 잠근 동안 다른 요청은 기다린다.

- Delivery 준비: 사용자 잠금 → 구독 확인 → 기존 슬롯·미완료 확인 → 다음 글 재조회 → 최신 Revision 선택 → 저장·슬롯 예약.
- Delivery 시작·결과 기록: owner ID 조회 → 사용자 잠금 → Delivery 재조회 → 상태 전이. 잠금 전에 엔티티 전체를 읽지 않아 대기 후 오래된 상태를 재사용하지 않는다.
- 구독 생성·변경: 같은 사용자 잠금 → 존재 확인 → 서버 Clock 조회 → 원자적 변경. 읽기는 요일을 EntityGraph로 함께 조회하며 DTO를 트랜잭션 안에서 만든다. 발송 준비와 정지·요일 변경이 서로 엇갈리지 않게 한다.
- 공개: Topic 잠금 → Letter 중복 확인 → Letter·Revision 저장 → GENERATED·ACTIVE 전환.
- Revision 추가: Letter 잠금 → 최신 번호 조회 → 다음 번호 저장. 동시 수정이 같은 버전 번호를 만들지 않는다.
- 순서·보관 변경: Topic 잠금 → Topic과 연결 Letter 갱신.

사용자 사이에는 서로 다른 잠금을 사용한다. 실제 쿼리를 포함한 PostgreSQL 통합 테스트가 동시 준비 2건의 동일 Delivery 재사용과 동시 시작 2건 중 하나만 성공함을 확인한다.

DB UNIQUE 제약은 서비스 밖에서 들어온 중복 쓰기를 차단하는 마지막 방어선이다. 준비와 외부 API 사이의 실패까지 보장하는 것은 아니다. `LetterDispatchService`는 DB 잠금·트랜잭션 밖에서 이메일을 호출하고 `DispatchStore`의 별도 트랜잭션으로 결과를 기록한다.

## 설정과 DB

- 기본 `application.yml`: 필수 DB·인증 base URL 환경변수, Flyway, JPA validate, 세션 보안.
- `local`: 로컬 Compose 연결값·Mailpit SMTP·HTTP 개발용 쿠키.
- `prod`: 필수 DB 환경변수와 JPA validate를 유지한다. Docker/Compose·CI 구성과 사용자 배포 절차는 [DEPLOYMENT.md](DEPLOYMENT.md)를 따른다.
- 테스트: `@DynamicPropertySource`로 임시 PostgreSQL 접속 정보를 주입. H2로 대체하지 않는다.
- Compose는 `csletter-local` 프로젝트, 별도 볼륨, loopback 55432 포트만 사용한다.
- 기존 마이그레이션은 적용 후 수정하지 않고 다음 버전 파일을 추가한다. `Flyway clean`은 금지한다.

## 이후 확장

M5 콘텐츠 생성과 M6 예약·복구를 추가했다. 다음은 운영 배포 준비다. Provider 접수 성공·전달·Bounce·수신 거부·불확실한 PROCESSING은 M4에서 분리한다. 외부 exactly-once는 보장하지 않으며 장애 한계를 문서화한다.

## 인증·메일 경계

Spring Security의 `oneTimeTokenLogin()`을 사용한다. 직접 AuthenticationManager·세션 저장 로직을 만들지 않고, 검증된 OTT 필터·Provider·SecurityContext 저장·CSRF·세션 ID 변경·로그아웃에 연결한다. 토큰 원문 저장을 피하기 위해 `OneTimeTokenService`만 지문 기반 JDBC 구현으로 교체한다. 자세한 책임은 [AUTH.md](AUTH.md)에 정리한다.

요청 제한은 독립 트랜잭션으로 기록하여 잘못된 인증 시도도 카운터에 남긴다. 브라우저 바인딩은 세션에 32바이트 난수를 보관하고 DB에는 그 지문만 저장한다. 로그인 성공 시 세션 ID는 바뀌지만 바인딩 속성은 유지된다.

`AuthMailSender`는 작은 인증 메일 경계다. local은 Spring Mail → Mailpit, nonlocal Resend 설정은 기존 Resend Adapter를 재사용하고 disabled이면 발송을 거부한다. 토큰 저장 트랜잭션이 끝난 후 SMTP/HTTP를 호출한다. 인증 발송 확보는 유효한 토큰/이메일 잠금으로 탈퇴와 직렬화하되 네트워크 동안 잠금을 유지하지 않는다. 메일 실패 시 별도 트랜잭션으로 링크를 폐기하고 일반적인 503을 반환한다. 실제 외부 호출 검증은 사용자 준비 후 진행한다.

## Letter 이메일 경계

`LetterDispatchService`의 순서는 준비 트랜잭션 → 작업 확보·고정 요청 저장 트랜잭션 → Provider HTTP/SMTP → 결과 기록 트랜잭션이다. 외부 요청 동안 사용자 잠금을 놓으므로 구독 정지 요청이 오래 기다리지 않는다. 이미 시작한 발송의 결과는 정지 후에도 보존한다.

작업자 UUID와 5분 시각으로 동시에 같은 Delivery를 시작하지 못하게 한다. 이전 작업자의 늦은 실패 응답은 새 작업을 덮어쓰지 않지만 확실한 접수 성공은 기록한다. Resend 재시도는 최초 시도부터 23시간 내 같은 키·고정 요청만 사용한다. SMTP는 멱등성을 제공하지 않아 결과 불명이나 작업자 종료 시 REVIEW로 보류한다.

`LetterEmailRenderer`는 고정 Revision에서 Markdown을 HTML로 변환하고 jsoup 허용 목록으로 정리한다. 본문은 `email/letter.html`, 공통 메일 프레임은 `email/layout.html`이다. `LetterMailProvider`는 전송·메시지 조회에 필요한 작은 인터페이스만 제공한다. 인증용 `AuthMailSender`는 기존 동작을 유지한다.

Webhook은 Svix 검증 후 최소 이벤트를 저장한다. 사용자 잠금 뒤 접수·전달 상태를 반영하며 응답 전 도착한 이벤트도 나중에 연결한다. 세부 계약과 부정적 결과 우선순위는 [EMAIL_DELIVERY.md](EMAIL_DELIVERY.md)에 정리한다.

## 콘텐츠 생성 경계

`LetterGenerationService`는 Source → Writer → Reviewer → Rule → 공개를 조합하며 트랜잭션을 열지 않는다. `GenerationStore`의 호출마다 짧은 트랜잭션으로 Topic 잠금·10분 작업 소유권·시도 이력을 처리한다. HTTP 수집/LLM 중 잠금이 없으므로 다른 Topic 처리나 순서 변경이 오래 기다리지 않는다. 공개 시 현재 순서와 검증한 초안을 다시 확인한다.

SourceRetriever/LlmProvider만 실제 교체 경계다. Writer/Reviewer는 서로 다른 Prompt·모델 요청을 구성하고 같은 Adapter를 사용한다. 기본 disabled, local은 Fake+Source Fixture로 고정하며 실제 OpenAI는 nonlocal 명시적 설정으로만 사용한다. 과금 호출은 기본 테스트에서 제외한다. Source HTTP는 연결 시 공개 IP 검사·TLS·호스트 허용 목록·리다이렉트/크기/시간 제한을 적용한다. 세부 계약은 [LETTER_GENERATION.md](LETTER_GENERATION.md)를 따른다.

콘텐츠 생성과 개인별 발송을 서로 호출하지 않는다. 보류 Topic 이후 Letter를 먼저 저장할 수 있어도 기존 ProgressService가 앞선 콘텐츠 공백을 막는다. 정기 실행·슬롯 중복 방지·자동 재시도 순회는 M6의 scheduler 패키지가 담당한다.

## 자동화 실행 경계

`AutomationScheduler`의 세 콜백은 설정 확인 뒤 `AutomationService`를 호출한다. Spring의 scheduling pool은 3개로 설정해 신규 생성·발송·복구 콜백을 분리한다. 단일 애플리케이션을 전제하며 분산 스케줄러를 추가하지 않는다.

`ScheduledJobStore`가 짧은 트랜잭션으로 날짜/유형 UNIQUE 슬롯과 대상 목록을 만들고 15분 슬롯 작업 소유권을 잡는다. 생성은 선택 Topic UUID를 저장한 뒤 기존 generate(UUID)를 호출한다. 재시작 후 다음 Topic을 다시 고르는 오류를 막으며 M5 선택 쿼리와 상태 전이를 재사용한다. 발송은 한 번에 25명, 매 대상 전에 소유권을 갱신하며 M4 sendDue를 호출한다. 미처리 대상만 이어가고 대상별 DB 오류는 60초 후 재시도하여 다른 사용자를 막지 않는다.

Recovery는 시작된 Delivery → 미완료 슬롯 → 기존 생성 작업을 순회한다. 외부 SMTP/HTTP/LLM 동안 슬롯·사용자·Topic DB 잠금을 잡고 있지 않는다. 외부 호출의 작업 소유권은 기존 5분/10분 모델이 최종 기준이다. 슬롯 checkpoint에는 소유권 검사를 적용한다.

구독 일시정지/요일 변경과 발송의 경계는 `DispatchStore.claim`의 사용자 잠금이다. 변경이 먼저 완료되면 아직 시작하지 않은 요청은 제외한다. claim이 먼저 완료되면 외부 요청은 시작한 것으로 간주하며, 이후 정지 요청으로 이미 진행 중인 Provider 요청을 취소하지 않는다. 접수 결과와 Delivery 이력은 보존한다.

메트릭은 DB의 실제 상태를 집계한 Actuator gauge다. 슬롯 완료는 대상의 처리·인계를 뜻하며 실제 수신함 전달 성공을 뜻하지 않는다. 상세 운영 계약은 [SCHEDULER.md](SCHEDULER.md)를 따른다.

## MVP 운영 경계

- ResendAuthMailSender는 기존 LetterMailProvider/ResendMailProvider를 재사용한다. 인증용 metadata는 AuthMailStore로 분리하고 LetterDelivery·원문 인증 payload를 만들지 않는다. MailProviderLimits가 Letter/인증의 공통 Provider 속도를 제한한다.
- Tomcat RemoteIpValve는 prod의 정확한 Traefik IP만 신뢰한다. 임의 Forwarded 헤더는 사용하지 않는다. 일반 계정용 운영자 권한을 추가하지 않고 metrics HTTP는 모두 거부한다.
- AccountDeletionService는 이메일 advisory lock과 User 행 잠금으로 삭제를 직렬화한다. 외부 호출을 기다리며 잠그지 않고 유효한 발송 소유권이 있으면 409로 재요청한다. 탈퇴 UUID는 세션 필터가 더 이상 허용하지 않는다.
- 실제 OpenAI Adapter의 beforeCall이 LlmCallBudget(REQUIRES_NEW)을 통과한다. KST 날짜 PK의 조건부 upsert로 동시 요청/재시작에도 한도를 유지한다. HTTP 동안 DB TX는 없다.
- CurriculumImporter는 명시 CLI의 소량 JSON을 추가만 한다. 공개 운영 API·수동 콘텐츠 승인 단계가 아니다.
- GitHub-hosted CI가 테스트/이미지를 게시하고 사용자만 홈서버 Compose를 조작한다. 운영자 화면·분산 큐·새 모니터링 인프라는 없다.

## 엔티티와 관계

| 엔티티 | 책임 | 핵심 제약 |
|---|---|---|
| User | 계정 이메일·소유권 인증 시점 | `email UNIQUE`; 소문자·양끝 공백 제거; `email_verified_at` |
| Subscription | 사용자별 구독 상태·설정 적용 시점 | `user_id UNIQUE`; User와 1:1 |
| SubscriptionSchedule | 선택 평일 | `(subscription_id, weekday) UNIQUE`; 월~금 |
| Topic | 면접 질문·분류·생성 상태·원본 순서 | `sort_order UNIQUE`, 양수 |
| Letter | 공유 콘텐츠의 불변 ID·현재 공개 상태·순서 | `topic_id UNIQUE`; `sort_order UNIQUE`, 양수 |
| LetterRevision | 제목·Markdown의 변경 불가능한 버전 | `(letter_id, revision) UNIQUE`; 버전 양수 |
| LetterDelivery | 사용자별 예약·선택 Revision·발송 결과 | `(user_id, letter_id) UNIQUE`, `(user_id, scheduled_at) UNIQUE` |

모든 ID는 UUID다. `created_at`은 UTC Instant를 PostgreSQL `TIMESTAMPTZ`에 저장한다. 표시와 예약 판별은 KST로 변환한다. ID에는 순서나 날짜 의미를 넣지 않는다.

```mermaid
erDiagram
    USER ||--o| SUBSCRIPTION : subscribes
    SUBSCRIPTION ||--|{ SUBSCRIPTION_SCHEDULE : selects
    TOPIC ||--o| LETTER : generates
    LETTER ||--|{ LETTER_REVISION : versions
    USER ||--o{ LETTER_DELIVERY : receives
    LETTER ||--o{ LETTER_DELIVERY : tracks
    LETTER_REVISION ||--o{ LETTER_DELIVERY : fixes_content
```

## 상태 전이

- Subscription: `ACTIVE ↔ PAUSED`. 재개 시 설정 적용 시점을 갱신하고 선택 요일·Delivery는 보존한다.
- Topic: `PENDING → GENERATED`, 실패 보류 시 `PENDING → DEFERRED`, 복구 시 `DEFERRED → GENERATED`. 명시적인 제외는 `ARCHIVED`다.
- Letter: 저장 시 `DRAFT`, Revision을 함께 저장한 뒤 `ACTIVE`, 제외 시 `ARCHIVED`. 현재 `publish()`는 저장부터 공개까지 원자적으로 완료하므로 DRAFT가 외부에 노출되지 않는다.
- Delivery: `PENDING → PROCESSING → SENT` 또는 `PROCESSING → FAILED → PROCESSING`. SENT는 접수 성공의 끝 상태이며 전달 결과는 별도 저장한다. 확실한 접수 Webhook은 FAILED에서 SENT로 복구할 수 있다.

PROCESSING에서 앱이 중단되면 외부 접수 여부가 불확실할 수 있다. M4의 명시적 재시도는 5분 소유권 만료와 Provider 멱등성·23시간 기한을 확인하며 SMTP는 REVIEW로 보류한다. M6 Recovery가 만료·retry_at을 점검하여 기존 발송 로직을 호출한다. 실패 원인은 Secret·Provider 본문 대신 짧은 `failure_code`만 기록한다.

## 다음 Letter 계산

1. 미완료 Delivery가 있으면 해당 Letter를 우선한다. FAILED·PENDING은 재사용, PROCESSING은 추가 준비를 막는다.
2. 없다면 ACTIVE Letter 중 `NOT EXISTS(해당 사용자·Letter의 SENT Delivery)`인 첫 글을 `sort_order, id`로 찾는다.
3. 해당 위치 앞에 PENDING·DEFERRED Topic 또는 DRAFT Letter가 있으면 콘텐츠 부족으로 보류한다.
4. 최신 Revision을 고정한 Delivery를 만들며 이후 수정은 그 선택을 바꾸지 않는다.

`nextLetter()`는 진도 조회다. PAUSED 사용자의 진도도 조회할 수 있으며 발송 가능 여부는 `prepareDueDelivery()`에서 별도로 판별한다. 빈 결과는 완료뿐 아니라 콘텐츠 부족·ARCHIVED 미완료 이력일 수도 있다. 원인별 UI 응답은 이후 API 단계에서 확장한다.

ARCHIVED Letter에 미완료 Delivery가 남으면 자동 재발송·자동 건너뛰기 모두 보류한다. 이력 삭제나 SENT 위조로 우회하지 않으며 후속 운영 정책으로 해결한다.

## Revision과 DB 무결성

- 수정은 새 Revision 추가다. 기존 Revision 필드는 `updatable=false`, 도메인 수정 메서드도 없다.
- Delivery는 실제 준비한 `revision_id`를 고정한다. 실패 재시도에도 같은 Revision을 사용한다.
- DB의 `(letter_id, revision_id)` 복합 외래키로 다른 Letter의 Revision을 참조하는 잘못된 기록을 막는다. 각각의 JPA 관계와 단일 외래키에 더한 안전장치다.
- 외래키에는 삭제 CASCADE를 사용하지 않는다. 구독 요일 변경은 JPA orphanRemoval로 해당 설정 행을 제거하고, 탈퇴는 사용자 잠금 아래 명시적인 FK 삭제 순서를 따른다. 보존 정책은 [PRIVACY.md](PRIVACY.md)를 따른다.
- 최소 1개 요일은 엔티티에서 검사한다. 여러 행의 개수 조건이므로 단순 CHECK로 표현하지 않는다. DB에 직접 빈 구독을 입력하는 경로는 지원하지 않는다.

## 순서의 책임

Topic의 `sort_order`가 기준이며 `CurriculumService`가 Letter와 함께 갱신한다. 동일 Topic의 중복 공개는 Topic 행 잠금 및 `topic_id UNIQUE`로 차단한다. 이중 저장은 두 도메인의 순서 필드를 명시적으로 유지하기 위한 선택이다. Repository 또는 수동 SQL로 순서를 각각 변경하지 않는다.

DB는 서로 다른 두 테이블의 순서 동일성이나 ACTIVE Letter의 최소 한 Revision 조건을 직접 강제하지 않는다. 해당 불변식은 공개·순서 변경 서비스의 트랜잭션 책임이며 통합 테스트로 검증한다.

`last_delivery_slot`은 Subscription에서 이미 예약한 가장 최근 슬롯을 기억한다. **진도 정보가 아니라 작업 재실행 방지 정보**다. 실패 재시도를 다른 날 처리한 뒤 같은 슬롯을 재실행해도 다음 글을 준비하지 않게 한다. 슬롯은 과거로 되돌려 처리하지 않는다.

## 조회 인덱스

- `letters(sort_order, id) WHERE status='ACTIVE'`: 순서대로 활성 콘텐츠 탐색.
- `letter_deliveries(user_id, letter_id) WHERE status='SENT'`: 이미 수신한 글 제외.
- `letter_deliveries(user_id, created_at, id) WHERE status<>'SENT'`: 미완료 우선 탐색.
- `topics(sort_order) WHERE status IN ('PENDING','DEFERRED')`: 앞선 생성 공백 탐색.
- `subscription_schedules(weekday, subscription_id)`: 향후 요일별 대상 조회.

UNIQUE 자체도 인덱스를 만든다. 실제 대규모 데이터에서의 실행 계획·처리량 검증은 아직 수행하지 않았다.

## 추가 저장 모델

| Flyway | 주요 저장 모델과 책임 |
| --- | --- |
| V2 인증 | `auth_tokens`: SHA-256 토큰/브라우저 지문과 소비 시각. `auth_rate_limits`: scope·subject 지문의 요청 제한. 소비와 User upsert는 한 트랜잭션 |
| V3 이메일 | `delivery_dispatches`: Delivery PK/FK·멱등 키 UNIQUE·고정 요청·작업 소유권·전달 결과. `email_provider_limits/events`: Provider 공통 제한·이벤트 중복 제거. `email_suppressions`, `development_mail_users`: 수신 차단·개발 계정 표시 |
| V4 생성 | `topic_sources`, `topic_generation_jobs`, `generation_attempts/sources/calls`, `generation_provider_limits`, `development_generation_topics`: 출처·초안·소유권·총 4회/cycle·미확인 사용량·개발 Topic. 초안은 Letter가 아니며 검증 후 공개한다 |
| V5 예약 | `scheduled_job_runs`: 날짜/유형 UNIQUE·15분 소유권·고정 Topic. `scheduled_delivery_targets`: (run_id,user_id) PK·대상 snapshot·checkpoint. M4/M5 상태와 본문을 중복 저장하지 않는다 |
| V6 MVP | 과거 동의를 소급 부여하지 않는 동의 버전/시각, `auth_mail_requests`의 최소 인증 발송 추적, `recipient_suppressions`의 90일 수신자 지문, `llm_daily_usage`의 KST 일일 호출 수 |

정확한 컬럼·FK·인덱스는 적용된 Flyway 마이그레이션이 기준이다. 원문 인증 토큰은 저장하지 않는다. 고정 뉴스레터 요청은 민감 데이터이므로 로그·API에 노출하지 않으며 탈퇴와 보존 정리는 [PRIVACY.md](PRIVACY.md)를 따른다.

## 사용자 화면

사용자용 정적 HTML 7개는 `static/auth/auth.css`의 인디고·중립색·공통 카드/버튼을 공유하고, 구독 요일은 실제 checkbox를 타일로 표현한다. 홈의 메일 카드는 예시이며 주제 선택·진도 조회 API는 추가하지 않았다. 로그인 상태에 따른 폼/구독 버튼 전환, 초기 구독 조회 전 입력 비활성화, 선택 일정 미리보기와 저장 성공 메시지, 탈퇴 확인 후 버튼 활성화를 제공한다. 키보드 포커스·본문 바로가기·상태 알림·동작 줄이기 설정을 지원한다. CSP·공개 자산 경로는 유지한다.

이메일은 [EMAIL_DELIVERY.md](EMAIL_DELIVERY.md)의 공통 템플릿을 사용한다. 디자인·빌드·실제 API/외부 Provider 검증의 구분은 [VERIFICATION.md](VERIFICATION.md)에 모은다.

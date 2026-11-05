# 아키텍처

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
- `prod`: 필수 DB 환경변수를 사용하고 JPA validate를 유지. 배포 구성은 아직 없다.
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

`LetterEmailRenderer`는 고정 Revision에서 Markdown을 HTML로 변환하고 jsoup 허용 목록으로 정리한다. 레이아웃은 별도 `email/letter.html`이다. `LetterMailProvider`는 전송·메시지 조회에 필요한 작은 인터페이스만 제공한다. 인증용 `AuthMailSender`는 기존 동작을 유지한다.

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

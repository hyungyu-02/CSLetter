# 정기 실행·재시도·복구 (Milestone 6)

## 실행 시간과 역할

모든 예약은 **Asia/Seoul** 날짜/시각이며, DB에는 UTC Instant(TIMESTAMPTZ)를 저장한다. Clock은 주입하고 Spring `@Scheduled`에는 Zone을 명시한다. OS/JVM이 UTC여도 KST 예약을 따른다. 공휴일을 제외하지 않는다.

| 역할 | 예약/점검 | 호출·책임 |
|---|---|---|
| Generation | 월~금 02:00 | Source가 있는 다음 생성 가능 Topic 선택 → 슬롯에 UUID 고정 → 기존 generate(UUID), 하루 신규 작업 1개 |
| Delivery | 월~금 08:00 | 인증된 ACTIVE·요일·설정 경계·수신자 차단 확인 → 고정 대상 목록 → 기존 sendDue(user, slot) |
| Recovery | 기본 30초 fixedDelay | 기존 Delivery retry/5분 만료 → 시작된 슬롯 재개 → 기존 생성 job retry/10분 만료 |

복구 점검은 신규 슬롯을 만들지 않는다. 실제 next retry는 기존 `retry_at`과 Provider 공통 cooldown이 결정하며 점검 간격을 짧게 바꿔도 대기와 시도 상한을 우회하지 않는다. `fixedDelay`이므로 긴 작업 뒤 다음 점검까지 설정된 간격을 기다린다. Spring scheduling pool 3개가 세 정기 콜백을 분리하며 Recovery 내부는 순차 처리한다. 대규모/다중 인스턴스 실행은 범위 밖이다.

## 활성화 설정

| 프로퍼티 | 환경변수 | 기본 |
|---|---|---|
| csletter.scheduler.generation.enabled | SCHEDULER_GENERATION_ENABLED | false |
| csletter.scheduler.delivery.enabled | SCHEDULER_DELIVERY_ENABLED | false |
| csletter.scheduler.recovery.enabled | SCHEDULER_RECOVERY_ENABLED | false |
| csletter.scheduler.recovery.interval-millis | SCHEDULER_RECOVERY_INTERVAL_MS | 30000 (허용 1000~3600000) |

local 및 일반 자동화 테스트는 기본 비활성화다. `AutomationScheduler` 콜백은 플래그를 검사한다. 테스트 Harness는 local Fake/Mailpit 설정을 명시적으로 활성화하고 콜백을 직접 호출한다. 내부 서비스는 스케줄/테스트가 공유하는 호출 경계이며 외부 HTTP API로 노출하지 않는다.

- Generation 활성화에는 enabled LLM, Delivery 활성화에는 enabled mail이 필요하다.
- Recovery에는 적어도 하나의 Provider가 필요하다. 설정된 Provider의 기존 작업만 처리하므로 Generation/Delivery 신규 예약 플래그를 꺼도 Recovery를 켜서 기존 작업을 마무리할 수 있다.
- local 자동화는 Fake LLM/Mailpit만 허용한다. 생성은 development_generation_topics, 발송·복구는 development_mail_users 표시가 있는 대상만 사용한다. 기존 `/dev/generation`, `/dev/email`의 인증/CSRF/지정 계정 제한은 그대로다.
- prod 자동화는 OpenAiLlmProvider/ResendMailProvider 실제 Adapter 타입을 검사한다. Fake를 실제 이름으로 위장해도 허용하지 않는다. 기존 Provider 구성 검증이 모델·API Key·Webhook 서명 Secret·HTTPS URL·링크 Secret을 먼저 검사한다.
- test 자동화가 활성화되어 있을 때 실제 OpenAI/Resend Adapter는 거부한다. Fake/Mock으로 검증한다.
- 기동 로그는 활성화 플래그와 Provider 이름만 표시한다. Secret/이메일/본문은 출력하지 않는다.

## 슬롯과 중복 방지

신규 슬롯 시작은 예약 시각의 **첫 1분 (02:00:00~02:00:59 / 08:00:00~08:00:59 KST)** 에만 허용한다. cron 호출이 조금 늦어도 예정 시각을 00초로 정규화하며 다음 분부터는 새 슬롯을 생성하지 않는다. 09:00 부팅해도 누락된 08:00 슬롯을 새로 만들지 않는다. 이 정책은 늦은 신규 발송보다 소급 금지를 우선한다.

V5의 `scheduled_job_runs`는 `(kind,slot_date)` UNIQUE, `scheduled_delivery_targets`는 `(run_id,user_id)` PK다. 시작 트랜잭션에서 대상 UUID 목록을 고정한다. 대상 저장은 아직 Delivery가 없는 사용자를 찾기 위한 최소 기록이며 실제 발송 상태를 복제하지 않는다.

- 고정한 생성 Topic이 다른 작업에서 이미 공개되거나 ARCHIVED가 되면 슬롯을 종료한다. 재실행으로 다음 Topic을 고르거나 무한히 재시도하지 않는다.
- 슬롯 작업자에는 15분 소유권과 UUID를 부여하고 대상마다 갱신한다. 이전 작업자의 만료 후 checkpoint는 거부한다.
- 실제 이메일의 소유권/멱등성은 M4의 5분 lease·고정 요청·멱등 키·사용자 잠금이 관리한다. 생성 공개는 M5의 10분 lease 검사로 보호한다.
- 발송은 한 배치 최대 25명이다. 미완료 대상은 30초 후 이어 처리하며 대상별 DB 오류는 60초 후 재시도한다. 다른 대상 처리는 계속한다. 전체 DB 장애로 기록조차 불가능하면 안전한 오류 코드만 로그에 남기고 lease 만료 뒤 재개한다.
- 접수 성공 뒤 슬롯 checkpoint 전에 종료돼도 기존 Delivery/Subscription watermark를 확인한다. 동일 슬롯에서 두 번째 새 Letter를 만들지 않는다.
- 기존 실패 Delivery가 다음 날짜의 신규 슬롯에서 선택되면 그 슬롯도 watermark로 예약한다. retry가 성공한 뒤 같은 슬롯을 재실행해도 다음 새 Letter를 시작하지 않는다.
- COMPLETED는 생성 작업 결과 기록 또는 발송 대상 처리/기존 Delivery로 인계 완료다. 모든 메일이 실제 수신함에 전달됐다는 뜻이 아니다.

## 재시작·구독 변경 정책

| 상황 | 동작 |
|---|---|
| 예약 시간에 앱이 중지, 슬롯 이력 없음 | 소급하지 않고 다음 정상 슬롯 대기 |
| 슬롯 시작 후 일부 사용자 처리, 앱 종료 | 저장된 고정 목록의 미완료 대상만 소유권 만료 뒤 복구 |
| 이전 KST 날짜의 아직 미처리 대상 | SLOT_EXPIRED로 완료, 새 Delivery 소급 시작 금지 |
| Delivery만 준비했지만 Provider 호출은 시작하지 않았고 날짜가 바뀜 | Recovery가 시작하지 않음. 다음 실제 선택 슬롯에서 같은 Delivery 재사용 가능 |
| Provider 요청을 시작한 Delivery | 선택 요일/08:00과 별도로 기존 23시간 기한 내 재시도. PAUSED/차단은 계속 확인 |
| 처리 중 새 회원/구독 생성 | 이전 목록에 추가하지 않음. 설정 이후 다음 선택 슬롯 대상 |
| 목록 저장 후 사용자 정지/요일 변경 | prepare 및 실제 claim의 사용자 잠금 아래 최신 상태 확인 |
| claim 뒤 사용자 정지 | 시작한 Provider 요청은 취소하지 않음. 결과 접수 성공은 SENT로 보존 |

같은 KST 날짜에 이미 시작한 슬롯의 미처리 대상을 이어 처리하는 것은 허용한다. 새로 만들지 않은 과거 슬롯과 구분한다. 일 경계를 넘긴 미처리 대상은 보수적으로 제외한다. 같은 날짜 복구에서도 현재 선택 요일과 설정 시점을 다시 확인한다.

## 기존 오류·Retry 정책 재사용

- **Generation:** 최초 1회 + 재생성 3회 = 총 4회/cycle. 1분/5분/30분, 영구 실패·4회 실패는 DEFERRED 24시간. 10분 lease 만료 → ABANDONED, 미완료 외부 호출 UNKNOWN, 다음 Backoff 이후 새 시도. 이전 작업자는 공개할 수 없다.
- **Delivery:** 총 5회, 1분/5분/30분/2시간 및 Retry-After. 최초 요청부터 23시간 이내 같은 전체 payload/Revision/Provider/key를 사용한다. SMTP 결과 불명·만료 안전 기한·Provider 변경은 REVIEW, 영구 실패는 PERMANENT, 시도 상한은 EXHAUSTED다.
- Recovery는 REVIEW/PERMANENT/EXHAUSTED를 자동 해제하지 않고 다음 Letter로 건너뛰지 않는다. 만료된 PROCESSING만 다시 판단한다. 아직 lease가 살아 있는 외부 호출은 중복 처리하지 않는다.
- Hard Bounce/Complaint/Suppressed는 기존 Webhook에 따라 구독 정지·영구 수신자 차단한다. resume만으로 차단을 지우지 않는다.
- Provider Delivered는 기존 서명 Webhook에서 반영한다. 모든 SENT 메시지를 30초마다 Provider 조회하는 기능은 추가하지 않았다. M4의 명시적 reconcile 수단과 Webhook을 유지한다.
- DB UNIQUE는 외부 exactly-once를 보장하지 않는다. SMTP 불명 상태와 Resend 키 유효기간 밖의 요청은 자동화를 보류하고 운영 확인이 필요하다.

## Source·콘텐츠 부족

등록 Source 없는 Topic은 스케줄러가 생성 시도를 시작하지 않는다. 이후 Topic의 Source가 있으면 그 Topic 생성은 가능하지만 앞선 공백을 ProgressService가 막는다. 임의 자료나 출처를 만들지 않는다.

`NO_TOPICS`/`NO_TOPICS_IN_SCOPE`: 미작성 후보/범위 없음. `MISSING_SOURCES`: 후보에 자료 연결 없음. `NOT_READY`: Source 후보가 있지만 Backoff/작업 중 등으로 실행 불가. 실제 시작 후 실패는 M5 job/attempt의 단계·코드에 기록한다. 발송할 글이 없으면 대상 결과 SKIPPED이고 Delivery/진도는 바꾸지 않는다.

일반 콘텐츠 등록은 아직 공개 관리 API를 만들지 않았다. 신뢰할 수 있는 내부 코드/수동 데이터 등록 절차에서 다음을 사용한다.

1. TopicRepository로 질문·분류·고유 sort_order를 저장한다. 중간 삽입/순서 변경은 CurriculumService로 Topic/Letter 일치를 유지한다.
2. GenerationStore.addSource(topicId, 공식 HTTPS URL, null)로 Topic당 1~3개 자료를 연결한다. SourcePolicy 허용 호스트·SSRF/크기/시간 검증을 적용한다. 기존 마이그레이션에 수백 개 질문을 추가하지 않는다.
3. 일반 자료에는 fixture_key를 사용하지 않는다. prod 선택은 개발 표시 Topic 및 fixture_key가 있는 Source를 제외한다.
4. 정기 생성 또는 명시적인 일반 생성 실행 후 Reviewer/Rule 검증 성공 여부를 확인한다. 이 확인은 사람 승인 단계가 아니며 초안 수동 공개·진도 조작을 허용하지 않는다.

신뢰 가능한 Source 실제 접근 여부와 실제 모델 콘텐츠 품질은 유료/운영 연동 전 별도로 검증해야 한다.

## 개발용 전체 자동화 Harness

Docker + JDK21 환경에서 기존 데이터와 독립적으로 실행한다.

```bash
./gradlew test --tests 'dev.csletter.scheduler.AutomationMailpitIntegrationTest'
./gradlew test --tests 'dev.csletter.scheduler.SchedulerIntegrationTest'
./gradlew test --tests 'dev.csletter.scheduler.SchedulerConfigTest'
```

첫 테스트는 임시 PostgreSQL17/Mailpit, 실제 Spring Boot HTTP 서버, Fake LLM, Fixture Source, 가변 고정 Clock을 사용한다. `/dev/generation`에서 사용하는 Topic Fixture를 먼저 만들고 `/dev/email` 구독 Fixture를 준비한다. 가상 월요일 02:00/08:00·수요일 02:00/08:00 콜백을 호출하고 반복 실행한다. 메일 2개·HTML/텍스트·검증 이력·Health UP·비인증 metrics 401을 검사한다. OS 시간을 바꾸지 않고 테스트 종료 시 임시 컨테이너가 제거된다. 비용 발생 API를 호출하지 않는다.

별도 시간 주입 HTTP API는 추가하지 않았다. 따라서 Production에는 새로운 개발 Scheduler API가 없다. 기존 개발 API의 인증/CSRF 제한과 prod Bean 제외는 회귀 테스트로 유지한다.

지속 local 확인은 README의 Compose/bootRun 절차와 활성화 환경변수를 사용한다. UI와 Mailpit은 기존 `/dev/generation`, `/dev/email`, `http://localhost:18025`를 사용한다. local 자동화는 테스트 Fixture로 표시된 Topic/계정만 대상으로 한다. 기존 계정·Delivery를 삭제하거나 Flyway clean/down -v로 반복하지 않는다. 초기화가 필요하면 새로운 전용 DB/Compose 프로젝트를 사용한다.

## 관측 수단

`/actuator/health`는 공개 UP/DOWN, `/actuator/metrics`는 MVP에서 모든 일반 세션의 HTTP 접근을 거부한다. 내부 gauge는 유지한다. 아래 gauge는 앱 내부에 유지하지만 공개 HTTP로 조회하지 않는다. 소규모 운영은 앱 로그·읽기 전용 DB 집계부터 확인한다(DEPLOYMENT.md).

- `csletter.automation.generation.last.run`, `delivery.last.run`: 마지막 시작 슬롯 UTC epoch 초 (없으면 0).
- `generation.succeeded`, `generation.failed`, `generation.waiting`: 완료 job / 실패·ABANDONED attempt / WAITING·DEFERRED·PROCESSING job 수.
- `delivery.accepted`, `delivery.failed`, `delivery.waiting`, `delivery.review`: 실제 Delivery/dispatch 상태 집계.
- `runs.pending`, `targets.pending`, `targets.failed`: 미완료 슬롯·대상과 실패/DB 오류 대상 수.
- `failure`: 이번 앱 실행에서 Scheduler 오류가 한 번이라도 발생하면 1. 최근 역할별 안전한 오류 코드는 WARN 로그와 AutomationService.lastFailure에 남긴다. 재시작 시 메모리 오류 표시는 초기화되며 DB 기록은 보존된다.

로그는 역할·고정 코드만 남긴다. 메트릭은 집계만 노출하고 이메일·토큰·본문/Prompt·Secret을 라벨로 사용하지 않는다. DB 조회 불가 시 gauge는 NaN으로 응답하며 정상 0으로 위장하지 않는다. 집계 gauge는 전체 보존 이력 기준이며 일별 처리량/알림 대시보드는 추가하지 않았다.

## Production 적용 전 준비 (실행하지 않음)

DB_URL/DB_USERNAME/DB_PASSWORD, SPRING_PROFILES_ACTIVE=prod, HTTPS AUTH_BASE_URL 및 Secure cookie 설정을 준비한다. 생성에는 LETTER_GENERATION_PROVIDER=openai, OPENAI_API_KEY, LETTER_WRITER_MODEL, LETTER_REVIEWER_MODEL; 발송에는 LETTER_MAIL_PROVIDER=resend, RESEND_API_KEY, LETTER_FROM, RESEND_WEBHOOK_SECRET, EMAIL_LINK_SECRET이 필요하다. Secret 값은 보고/로그/Git에 저장하지 않는다.

Resend 도메인/DKIM·서명 Webhook endpoint, 실제 공식 Source가 연결된 커리큘럼, DB 백업/복원, 시간 동기화, 접수 불명 REVIEW 처리·차단 해제·보존/삭제 정책, 인증 메일 Provider가 필요하다. prod 인증 메일은 MVP에서 Resend로 연결했다. 실제 계정·도메인·수신/서명 Webhook은 사용자 검증 전이므로 운영 검증 완료로 간주하지 않는다.

준비 및 제한된 실제 연동 검증 후 역할별 환경변수로 명시적 활성화한다. 이번 작업은 운영 배포·실제 OpenAI/Resend 요청을 수행하지 않았다.

MVP 실제 OpenAI의 전체 호출 중지/일일 quota는 신규 생성과 Recovery 모두 공통 적용한다. 별도의 매시간 개인정보 정리는 콘텐츠 Scheduler flag와 독립적이다. 홈서버는 사용자가 직접 적용하며 DEPLOYMENT.md를 따른다.

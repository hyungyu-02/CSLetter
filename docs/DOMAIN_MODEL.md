# 도메인 모델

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
- 외래키에는 삭제 CASCADE를 사용하지 않는다. 구독 요일 변경만 JPA orphanRemoval로 해당 설정 행을 제거한다. 탈퇴 삭제 순서·보존 정책은 별도 작업이다.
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

## 인증 저장 모델: Milestone 2

기존 7개 엔티티와 V1은 유지하고 V2에서 `users.email_verified_at`과 두 인증용 테이블을 추가한다. 인증 토큰·요청 제한은 원자적 SQL이 필요한 작은 저장 모델이므로 JPA 엔티티를 추가하지 않고 JdbcTemplate을 사용한다.

| 테이블 | 저장값 | 책임 |
|---|---|---|
| `auth_tokens` | 토큰 SHA-256 지문(PK), 정규화 이메일, 브라우저 바인딩 지문, 생성·만료·소비 시각 | 원문을 저장하지 않고 만료 전 한 번만 소비 |
| `auth_rate_limits` | scope·subject 지문(PK), 윈도우 시작, 요청 횟수 | DB upsert로 동시 요청 상한 보장 |

토큰 소비는 `UPDATE ... WHERE consumed_at IS NULL AND expires_at > now AND binding_hash = ? RETURNING email`로 한 요청만 성공시킨다. 같은 트랜잭션에서 `users`를 이메일 UNIQUE 기준으로 upsert한다. 다른 링크를 동시에 소비해도 계정은 하나다. 계정 생성이 실패하면 토큰 소비도 롤백된다.

기존 계정의 `email_verified_at`은 마이그레이션으로 인증된 것으로 간주하지 않고 NULL을 유지한다. 유효한 Magic Link 소비 시 인증 시점을 채우며 기존 ID·구독·Delivery는 보존한다. 신규 계정에는 Subscription을 자동 생성하지 않는다.

이메일마다 최대 3개 요청을 허용하는 동안에는 여러 링크가 존재할 수 있다. 새 요청이 기존 유효 링크를 자동 폐기하지 않으며 각각 한 번씩만 사용할 수 있다. 아직 사용하지 않은 토큰은 만료 조건 때문에 사용할 수 없고, 인증/이벤트 정리·보존·탈퇴는 MVP PRIVACY.md를 따른다.

## 구독 관리: Milestone 3

기존 Subscription·SubscriptionSchedule 및 V1 제약을 재사용한다. 새 마이그레이션은 필요하지 않다. `SubscriptionController`는 세션 사용자의 UUID와 요청만 전달하고, Service가 요일 검증·사용자 잠금·상태 전이·트랜잭션을 담당한다. 응답은 엔티티 대신 `SubscriptionView`로 반환한다.

- List 입력에서 중복·주말·null·1~5개 범위를 검증한 뒤 EnumSet으로 변환한다. 응답 요일은 월~금 순서다.
- 생성은 사용자 잠금 이후 존재 여부를 확인하여 동시 요청 한 건만 생성한다.
- 요일 교체는 겹치는 행을 유지하고 빠진 요일만 orphanRemoval로 삭제한다. 같은 목록이면 적용 시점과 행 ID도 유지한다.
- 정지·재개는 같은 상태의 요청을 허용한다. 실제 PAUSED → ACTIVE일 때만 설정 시점을 갱신한다. 과거 발송 소급은 하지 않는다.
- 구독 API는 Delivery Repository를 사용하지 않는다. 진행 중 결과 기록 및 미완료 재시도는 기존 DeliveryService의 책임이다.

## 이메일 발송 저장 모델: Milestone 4

V1·V2 엔티티/제약은 유지하고 V3에 JDBC 저장 모델을 추가한다. 여러 상태를 안전하게 원자적 SQL로 갱신하므로 별도 JPA 엔티티나 새 상태를 LetterDelivery에 추가하지 않는다.

| 테이블 | 관계·제약 | 책임 |
|---|---|---|
| `delivery_dispatches` | `delivery_id` PK/FK, 멱등 키 UNIQUE, `(provider, provider_message_id)` UNIQUE | 고정 요청 JSON, 최초 시도·5분 작업 소유권·다음 재시도·실패 분류·전달 결과 |
| `email_provider_limits` | Provider PK | 사용자 전체에 적용할 다음 호출 가능 시각·429 대기 |
| `email_provider_events` | `(provider,event_id)` PK, Delivery nullable FK | 최소 서명 이벤트 기록·중복 방지·접수 응답보다 먼저 온 이벤트 보관 |
| `email_suppressions` | User PK/FK | Hard Bounce·Complaint·Suppressed 수신자 차단 |
| `development_mail_users` | User PK/FK | 명시적으로 준비한 개발용 Mailpit 테스트 계정 표시 |

고정 요청에는 수신 이메일·서명 링크가 포함되므로 인증 토큰 지문 테이블과 성격이 다르다. 외부 멱등 요청을 동일하게 재현하기 위한 저장이며 API·로그에 공개하지 않는다. 보존·암호화·탈퇴 삭제 정책은 운영 단계에서 결정한다. 이벤트에는 원문·수신 주소를 저장하지 않는다.

FAILED를 다시 보낼 수 있는지는 `failure_kind`·`retry_at`·기한·시도 상한으로 판단한다. 영구 실패 및 REVIEW도 미완료 이력이므로 다음 Letter를 막는다. SENT 이후 Bounce는 진도를 되돌리거나 자동 재발송하지 않는다. 상태·우선순위·HTTP 계약은 [EMAIL_DELIVERY.md](EMAIL_DELIVERY.md)를 따른다.

## 콘텐츠 생성 저장 모델: Milestone 5

V1~V3를 그대로 유지하고 V4에 작업·시도·자료·모델 호출 기록을 나눈 JDBC 모델을 추가한다. 기존 Topic/Letter/Revision JPA 관계와 Delivery FK를 변경하지 않는다.

| 테이블 | 제약·책임 |
|---|---|
| topic_sources | Topic FK, (topic_id,url) UNIQUE, 자료 1~3개를 서비스에서 검증 |
| topic_generation_jobs | Topic PK/FK, READY/PROCESSING/WAITING/DEFERRED/SUCCEEDED/CANCELLED, 10분 소유권·총 4회/cycle·retry_at·공개 Letter FK |
| generation_attempts | (topic_id,cycle,attempt) UNIQUE, 질문/분류 snapshot·시도 상태·단계/코드·초안/검토/규칙 JSONB |
| generation_sources | (attempt_id,source_id) PK/FK, 실제 수집 URL·제목·시각·본문·SHA-256·LIVE/FIXTURE/FAILED |
| generation_calls | (attempt_id,role) PK/FK, 모델/Prompt/응답 ID·토큰 사용량·STARTED/RECEIVED/FAILED/UNKNOWN |
| generation_provider_limits | Provider PK, HTTP 429 전체 cooldown |
| development_generation_topics | Topic PK/FK, 개발 Fixture key UNIQUE |

초안에는 Letter ID가 없다. 공개 트랜잭션에서만 기존 CurriculumService가 현재 Topic 순서로 Letter UUID와 Revision 1을 생성한다. SUCCEEDED의 letter_id는 그 결과를 참조한다. SOURCE/WRITER/REVIEWER/REVIEW/RULE/DB_SAVE/RECOVERY 실패와 각 cycle을 보존한다.

만료 작업은 ABANDONED로 종료하며 늦은 작업자의 공개를 거부한다. 4회 실패 또는 영구 오류는 DEFERRED지만 완료가 아니다. retry_at 이후 새 cycle로 성공하면 원래 커리큘럼 위치에 공개되고 기존 사용자의 SENT 이력을 기준으로 정상 선택된다. 상태/공개/진도 계약은 [LETTER_GENERATION.md](LETTER_GENERATION.md)를 따른다.

## 예약 작업 저장 모델: Milestone 6

V1~V4를 변경하지 않고 V5를 추가한다. 핵심 JPA 엔티티/FK는 보존하며 예약 기록은 JDBC로 관리한다.

| 테이블 | 제약·책임 |
|---|---|
| scheduled_job_runs | (kind,slot_date) UNIQUE. KST 날짜·UTC 슬롯·RUNNING/COMPLETED·시작/완료·다음 복구·15분 작업 소유권·고정 생성 Topic FK·안전한 결과 코드 |
| scheduled_delivery_targets | (run_id,user_id) PK. 시작 시점 대상 snapshot·PENDING/DONE·DB 오류 60초 대기·결과 코드·선택 Delivery nullable FK |

대상 테이블은 아직 Delivery가 만들어지지 않은 사용자도 재시작 후 찾기 위해 필요하다. 재시도 횟수·Provider 요청·Revision·접수/전달 상태를 복제하지 않는다. 그것은 기존 delivery_dispatches/letter_deliveries와 generation job/attempt가 관리한다. 슬롯 저장에는 이메일·토큰·본문을 포함하지 않는다.

슬롯 UNIQUE와 사용자별 대상 PK, 기존 사용자 잠금·Delivery UNIQUE·Subscription watermark를 함께 사용한다. 기존 FAILED를 다음 슬롯에서 재처리한 경우도 watermark가 두 번째 새 Letter 시작을 막는다. 전체 슬롯 완료 후에도 FAILED/PROCESSING을 Recovery가 처리할 수 있다.

## V6 MVP 보강

- 기존 V1~V5는 변경하지 않는다. User/Subscription/Token에 동의 버전·시각을 추가하되 기존 데이터는 NULL로 남긴다.
- auth_mail_requests: 인증 요청 UUID, 수신자 지문, Provider Message ID, 시작·종료. 원문 주소/링크 없음. 학습 진도와 분리한다.
- recipient_suppressions: 수신자 지문 PK, 부정적 사유, 90일 만료. 탈퇴/재가입에도 남용 차단. 개인정보로 취급한다. 기존 email_suppressions는 계정 유지 동안의 차단에 그대로 사용한다.
- llm_daily_usage: KST 날짜 PK와 시작한 호출 수. Writer/Reviewer·실패·재시도 모두 포함, 금액 계산 아님.
- 탈퇴 시 회원별 관계와 발송 원문을 FK 순서로 삭제하며 콘텐츠·타인 이력을 유지한다. 정지는 기존대로 이력을 보존한다. 상세 기간은 PRIVACY.md를 따른다.

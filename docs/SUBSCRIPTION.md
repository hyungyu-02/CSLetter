# 구독 관리 — Milestone 3

## API 계약

모든 API는 기존 Spring Security 세션 인증을 사용한다. 소유자는 UserPrincipal UUID로 결정하며 userId를 입력받지 않는다. POST JSON에는 `weekdays`와 필수 `consent:true`, PUT에는 `weekdays`를 사용한다. pause/resume에는 본문이 필요하지 않다. 변경 요청은 CSRF 헤더가 필요하다. 상태는 직접 설정할 수 없고 정지·재개 동작으로만 바꾼다.

| 메서드·경로 | 성공 | 동작 |
|---|---|---|
| GET `/api/me/subscription` | 200 | 본인 상태·요일 조회 |
| POST `/api/me/subscription` | 201 + Location | 신규 ACTIVE 구독 생성 |
| PUT `/api/me/subscription/schedule` | 200 | 요일 전체 교체, 상태 유지 |
| PATCH `/api/me/subscription/pause` | 200 | PAUSED, 반복 요청은 그대로 유지 |
| PATCH `/api/me/subscription/resume` | 200 | ACTIVE, 이미 ACTIVE면 그대로 유지 |

POST 입력(PUT은 consent 없이 weekdays만):

```json
{"weekdays":["MONDAY","WEDNESDAY","FRIDAY"],"consent":true}
```

모든 성공 응답은 다음 모양이다. 요일은 월~금 순서이며 시각은 UTC Instant로 표현한다.

```json
{
  "id":"a7d0a064-5f7f-4300-bde7-0228c8b926b3",
  "status":"ACTIVE",
  "weekdays":["MONDAY","WEDNESDAY","FRIDAY"],
  "timeZone":"Asia/Seoul",
  "sendTime":"08:00:00",
  "scheduleChangedAt":"2026-10-11T22:59:00Z"
}
```

`id`는 구독 ID이며 사용자 ID가 아니다. `scheduleChangedAt`은 생성·실제 요일 변경·실제 재개의 적용 기준 시점이다. 정지 및 같은 설정의 재요청은 갱신하지 않는다. 예약 작업이나 다음 발송을 실제 생성하는 API는 아니다.

## 오류·재요청

오류 형식은 기존 인증 API와 같은 `{"code":"..."}`다. 내부 SQL·개인 정보·예외 본문을 반환하지 않는다.

| 상태 | code | 상황 |
|---|---|---|
| 400 | INVALID_SUBSCRIPTION_SCHEDULE | 누락·null·빈 목록·6개 이상·중복·주말·잘못된 enum/JSON·알 수 없는 필드 |
| 401 | UNAUTHENTICATED | 비로그인·세션 만료 |
| 403 | FORBIDDEN | CSRF 누락·불일치 |
| 404 | SUBSCRIPTION_NOT_FOUND | 조회·변경할 구독 없음 |
| 404 | USER_NOT_FOUND | 세션 사용자가 DB에 더 이상 없음 |
| 409 | SUBSCRIPTION_ALREADY_EXISTS | 이미 구독 존재; 기존 상태·요일 보존 |

CSRF 검사가 인증보다 먼저 실행될 수 있으므로 비로그인 변경 요청도 CSRF가 없으면 403일 수 있다. GET은 CSRF를 요구하지 않는다. POST가 성공한 뒤 응답을 잃었으면 GET으로 확인한다. 중복 POST는 409이며 기존 구독을 재개하거나 덮어쓰지 않는다. 같은 요일의 PUT과 반복 pause/resume는 200이다. 임의 상태 변경은 지원하지 않는다. 회원 탈퇴는 별도 DELETE /api/me이며 PRIVACY.md를 따른다.

## 트랜잭션과 일정 경계

생성·요일 변경·정지·재개는 User 행의 비관적 쓰기 잠금 후 처리한다. 같은 사용자의 요청은 순서대로 진행하며 기존 DeliveryService와 같은 잠금을 쓴다. DB의 `user_id UNIQUE`, `(subscription_id, weekday) UNIQUE`도 유지한다. 요일 교체는 한 트랜잭션에서 완료된다.

- 생성·실제 재개·실제 요일 변경 이후 처음 오는 선택 요일 KST 08:00부터 유효하다. 08:00 정각에 설정하면 해당 슬롯은 제외한다.
- 과거 슬롯은 소급하지 않는다. 공휴일은 따로 제외하지 않는다.
- 같은 선택의 재저장은 일정 변경이 아니다. 반복 요청으로 준비된 작업을 취소하지 않는다.
- 아직 시작하지 않은 작업은 새 설정으로 재검사한다. PROCESSING 결과 기록은 계속 허용한다.
- PAUSED에서도 요일을 변경할 수 있고 상태는 PAUSED로 유지한다. 재개 시 선택 요일·SENT 및 실패 기록·Revision·슬롯 watermark를 보존한다.

V1·V2와 JPA 매핑을 그대로 사용하므로 M3 마이그레이션은 추가하지 않는다.

## 설정 화면과 수동 확인

1. README의 로컬 실행 명령으로 PostgreSQL·Mailpit·앱을 실행한다.
2. `/auth/index.html`에서 Magic Link를 요청하고 같은 브라우저에서 확인한다.
3. **구독 설정하기**를 열거나 `/subscription/index.html`에 접근한다.
4. 요일을 선택하지 않고 시작해 오류를 확인한 뒤, 월·수·금 선택 → 시작 → ACTIVE와 선택 요일 확인.
5. 화·목으로 교체 → 저장 → 새로고침으로 저장 결과 확인.
6. 일시정지 → PAUSED, 요일 유지 → 요일 변경 → PAUSED 유지 → 재개 → ACTIVE 확인.
7. 로그인 화면에서 로그아웃하고 설정 화면을 다시 열어 로그인 안내와 비활성 입력을 확인한다.

화면 파일은 개인 정보 없이 공개하며 `/api/me` 및 구독 API는 인증이 필수다. 정적 HTML·JS·CSS만 사용하고 CSP를 유지한다. 변경 전 `/api/auth/csrf`에서 토큰을 받아 반환된 headerName으로 전송한다. 로그인·로그아웃 후 토큰 갱신은 [Spring Security 공식 CSRF 안내](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html)를 따른다.

구독 관리 자체는 발송을 실행하지 않는다. 실제 발송·예약은 EMAIL_DELIVERY.md와 SCHEDULER.md, 탈퇴는 PRIVACY.md의 별도 계약을 따른다. 자동화 및 브라우저 검증 기록은 [VERIFICATION.md](VERIFICATION.md)를 참조한다.

## Milestone 4와의 연결

Letter 학습 메일은 별도 Provider 경계로 구현하며 인증용 Mailpit 흐름·세션·일반 API CSRF는 유지한다. 이메일 하단의 서명 링크로 본인 구독을 PAUSED 처리할 수 있지만 계정·요일·Delivery는 보존한다. Hard Bounce·Complaint·Suppressed의 차단은 일반 resume으로 해제하지 않는다. 세부 계약은 [EMAIL_DELIVERY.md](EMAIL_DELIVERY.md)를 따른다.

## MVP 동의 추가

POST /api/me/subscription의 JSON은 weekdays와 consent:true가 필요하다. 누락/false는 400 SUBSCRIPTION_CONSENT_REQUIRED. 동일 TX에서 동의 버전·시각을 기록한다. PUT/PATCH의 기존 요일/정지/재개 계약은 동일하다. `/account.html`의 DELETE /api/me는 별개 탈퇴이며 회원 데이터·진도를 삭제한다.

## 사용자 화면 개선 (2026-11-05)

요일 입력은 기존 checkbox를 타일로 표시하며, 선택한 일정을 저장 전에 요약한다. 저장 성공은 별도 메시지로 안내한다. API의 ACTIVE는 화면에서 “학습 메일을 받고 있어요”, PAUSED는 “잠시 쉬어가는 중이에요”로 표시한다. 초기 구독 조회가 완료되기 전에는 요일·저장·동의를 비활성화하고, 비로그인 시 로그인 버튼을 안내한다. API·상태 전이·동의 계약은 유지한다. 화면 검증과 실제 서버 통합 검증의 구분은 [VERIFICATION.md](VERIFICATION.md)를 따른다.

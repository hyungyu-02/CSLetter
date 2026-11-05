# Letter 이메일 발송 — Milestone 4

## 구현 범위

다음 Letter 선택·고정 Revision·기존 구독 정책을 재사용한다. Resend adapter, 로컬 Mailpit, HTML/텍스트 렌더링, 접수/전달 상태, 제한된 재시도, 서명 Webhook, 구독 정지 링크를 구현한다. 이 문서는 M4 발송 계약이며 생성은 M5, 정기 실행·복구는 M6 SCHEDULER.md를 따른다. 운영 배포·실제 외부 발송은 수행하지 않았다. 인증 메일은 기존 `AuthMailSender`와 local Mailpit 흐름을 유지한다.

## 접수와 전달의 차이

| 저장값 | 의미 | 진도 |
|---|---|---|
| Delivery `PENDING` | 준비됨, 아직 시도하지 않음 | 유지 |
| `PROCESSING` | 한 작업자가 요청 처리 중 | 유지 |
| `SENT` | Provider API/SMTP 접수 확인 | 다음 미수신 글로 진행 |
| `FAILED` | 접수 실패 또는 결과 불명 | 같은 글에서 대기 |
| dispatch `NONE` | 전달 이벤트 미확인 | SENT를 되돌리지 않음 |
| `DELAYED` | 전달 지연 또는 Soft Bounce | SENT 유지 |
| `DELIVERED` | 수신 메일 서버의 접수 이벤트 | SENT 유지 |
| `FAILED` | 접수 후 전달 실패 이벤트 | SENT 유지 |
| `BOUNCED` / `COMPLAINED` / `SUPPRESSED` | Hard Bounce / Spam Complaint / Provider 차단 | SENT 유지, 구독 정지·수신자 차단 |

Delivered는 받은편지함 배치까지 보장하지 않는다. API 성공 뒤 실패한 글을 자동으로 다시 보내거나 진도를 되돌리지 않는다. 이미 고정한 Delivery의 Revision도 바꾸지 않는다.

## 호출 흐름과 동시성

`LetterDispatchService.sendDue(userId, slot)`은 기존 KST 선택 요일·설정 이후 슬롯·watermark·미완료 우선 로직을 이용한다. `retry(deliveryId)`는 명시적 재시도 호출이며 선택 요일을 기다리지 않지만 ACTIVE·검증된 이메일·Letter 활성 상태·수신자 차단·재시도 시각은 다시 확인한다. `reconcile(deliveryId)`는 알려진 Provider Message ID만 조회하며 재발송하지 않는다. 이 메서드는 내부 서비스이고 운영용 공개 발송 API는 없다.

1. 사용자 행 잠금으로 다음 Letter·최신 Revision을 고정한다.
2. 짧은 별도 트랜잭션에서 전체 요청 JSON·Provider·`csletter/{delivery UUID}` 키를 저장하고 작업자 UUID를 획득한다.
3. DB 트랜잭션과 잠금을 종료한 뒤 HTTP/SMTP를 호출한다.
4. 별도 사용자 잠금 트랜잭션에서 접수 결과·Message ID·재시도 시각을 기록한다.

`UNIQUE(user_id,letter_id)`는 그대로 유지한다. 5분 동안 유효한 작업 소유권(lease)이 있으면 두 번째 작업자는 외부 API를 호출하지 않는다. 이전 작업자의 늦은 실패는 새 작업을 덮어쓰지 않으며 확실한 성공은 기록한다. 발송이 이미 시작됐다면 구독 정지 이후에도 접수 결과를 저장한다.

전체 요청을 고정하는 이유는 같은 멱등 키라도 제목·본문·템플릿·토큰이 달라지면 Provider가 충돌로 거절하기 때문이다. 재시도는 렌더링을 다시 하지 않는다. Provider 설정 변경도 기존 요청을 새 Provider로 전송하지 않고 REVIEW로 보류한다.

## 재시도 정책

최초 시도 포함 **최대 5회**다. 실패 후 1분 → 5분 → 30분 → 2시간을 기다리며 Provider `Retry-After`가 더 길면 그것을 따른다. 다음 실행 시각을 저장할 뿐 잠든 HTTP 요청이나 자동 재시도 스케줄러를 만들지 않는다.

| 상황 | 분류·처리 |
|---|---|
| 일시 오류 / Rate Limit | `RETRYABLE`, backoff 후 같은 요청·키 |
| HTTP 408·5xx, Timeout, 응답 파싱 실패, 동일 키 처리 중 409 | `UNKNOWN`, 접수 실패로 단정하지 않고 같은 키로 안전 기한 내 재시도 |
| 잘못된 주소·발신자·키·요청 등 4xx, 본문 충돌 409 | `PERMANENT`, 자동 재시도 중단 |
| 5회 소진 | `EXHAUSTED`, 보류 |
| 안전 기한 초과·SMTP 결과 불명·Provider 변경 | `REVIEW`, 결과 확인 필요, 무작정 재발송 금지 |

Provider별 DB gate는 발송과 메시지 조회 모두에 기본 600ms 간격을 사용자 전체에 적용한다. 두 종류 요청의 429는 공통 대기 시각도 늘린다. 조회 실패는 이미 SENT인 발송 이력을 FAILED로 바꾸지 않는다. 반환 시점에 대기 중일 수 있으므로 FAILED/PENDING 응답 자체가 실제 API 호출을 의미하지 않는다. `LETTER_PROVIDER_MIN_INTERVAL_MS`로 조절한다.

[Resend 멱등 키는 24시간 유지](https://resend.com/docs/dashboard/emails/idempotency-keys)되므로 최초 시도 전 DB 기록 시각부터 **23시간**까지만 같은 키를 재시도한다. 중단된 PROCESSING은 5분 이후 같은 조건으로 복구하며, 기한 이후에는 REVIEW다. 알고 있는 Message ID는 GET 조회로 확인한다. ID 없이 성공 응답을 잃은 경우 키로 상태를 조회한다고 가정하지 않는다. 서명 이벤트의 Delivery tag로 연결하거나 Provider 대시보드에서 확인해야 한다.

Mailpit SMTP에는 외부 멱등 기능이 없다. SMTP 결과 불명 또는 작업자 종료는 자동 재발송하지 않는다. DB 기록 전에 서버가 종료되는 경우, Provider가 멱등 계약을 지키지 않는 경우, 사람이 REVIEW를 무작정 초기화하는 경우에는 완전한 중복 방지를 보장할 수 없다. DB UNIQUE만으로 외부 exactly-once를 보장하지 않는다.

## 렌더링과 데이터

- `LetterEmailRenderer`: CommonMark + GFM 표 → jsoup 태그/속성/HTTPS 링크 허용 목록 → 인라인 이메일 스타일. 원문 HTML은 실행되지 않는 텍스트로 변환하며 이미지·폼·이벤트 속성·위험 URL을 허용하지 않는다.
- `email/letter.html`: 640px 표 레이아웃, 모바일 글자 크기, 코드 줄바꿈·표 셀 스타일, 브랜딩·설정/정지 링크. 별도 웹 프레임워크는 없다.
- Plain Text는 정리된 DOM에서 코드 텍스트·행 단위 표·학습 자료 URL을 만든다. 200,000자 본문·10,000개 표 셀 상한을 둔다.
- `delivery_dispatches.payload`는 재시도용 고정 JSON이며 이메일 주소·서명 링크를 포함한다. 로그·상태 API에 공개하지 않는다. DB 접근을 제한하고 운영 시 보존/암호화 정책을 결정해야 한다.
- `email_provider_events`에는 이벤트 ID·타입·시각·메시지 ID·최소 연결 정보만 저장한다. 원문·주소·HTML·토큰을 저장하지 않는다.

## Webhook

`POST /api/email/webhooks/resend`에 `svix-id`, `svix-timestamp`, `svix-signature`와 변경하지 않은 JSON 본문을 전달한다. 공식 Svix Java 검증기를 사용하며 서명·5분 타임스탬프 범위를 통과한 뒤에만 파싱·저장한다. 일반 사용자 세션은 요구하지 않는다. 이 정확한 POST만 CSRF 예외다.

- 정상 204, 잘못된 서명/이벤트 400 `{ "code": "INVALID_WEBHOOK_SIGNATURE" }` 등, 설정 누락 503, 본문 65,536자 초과 413.
- 이벤트 PK `(provider,event_id)`로 중복을 방지한다. 알 수 없는 메시지도 최소 기록을 보관한다.
- `email.sent`, `email.delivered`, `email.delivery_delayed`, `email.bounced`, `email.complained`, `email.failed`, `email.suppressed`를 처리한다. 다른 유효 email 이벤트는 기록만 한다.
- `data.email_id`로 Delivery를 연결한다. 접수 응답 전 도착한 이벤트는 서명된 `data.tags.csletter_delivery` 또는 tag 배열의 UUID로 연결한다. tag 없이 먼저 왔다면 API 결과 저장 때 다시 연결한다.
- 결과 우선순위는 NONE < DELAYED < DELIVERED < FAILED < BOUNCED < SUPPRESSED < COMPLAINED다. 같은 결과는 최신 시각만 반영하며 늦은 Delivered가 Complaint 등을 덮어쓰지 않는다.
- `bounce.type=Permanent`만 Hard Bounce다. Transient는 DELAYED이고 나중 Delivered로 갱신할 수 있다. Provider 조회의 단순 bounced 결과에는 세부 분류가 없어 보수적으로 차단한다.
- Hard Bounce·Complaint·Suppressed는 PAUSED와 `email_suppressions`를 기록한다. 기존 resume API를 호출해도 발송 차단은 유지한다. 차단 해제·운영 검토 UI는 후속 운영 정책이며 구현하지 않았다.

서명 테스트는 로컬에서 `./gradlew test --tests 'dev.csletter.email.EmailDeliveryIntegrationTest'`로 실행한다. 테스트용 Svix secret·Fake Resend·실제 PostgreSQL로 정상/변조/만료 서명, 중복/역순/응답 전 이벤트를 검증하며 외부 API와 계정이 필요 없다. Mailpit은 전달 Webhook을 발생시키지 않는다.

공식 계약: [서명 검증](https://resend.com/docs/webhooks/verify-webhooks-requests), [이벤트 유형](https://resend.com/docs/webhooks/event-types), [메시지 조회](https://resend.com/docs/api-reference/emails/retrieve-email).

## 구독 정지 링크

일반 링크는 `/email/unsubscribe.html#token=...`다. 페이지 로드 시 fragment를 제거하고 **확인 버튼**의 CSRF 보호 `POST /api/email/unsubscribe`만 구독을 정지한다. 로그인이 없어도 서명 토큰이 해당 Delivery 소유자의 pause 권한만 제공한다. 다른 UUID로 변조하면 거절한다. 토큰은 HMAC-SHA256, Delivery UUID·90일 만료·용도 prefix에 묶인다. 정지는 멱등적이며 계정·요일·발송 기록을 보존한다.

[RFC 8058](https://datatracker.ietf.org/doc/html/rfc8058)의 `List-Unsubscribe`와 `List-Unsubscribe-Post`도 제공한다. 표준 one-click URL은 `/api/email/unsubscribe/one-click/{token}`이며 정확한 `application/x-www-form-urlencoded`의 `List-Unsubscribe=One-Click` POST만 허용한다. 이 POST는 쿠키/세션 대신 서명 토큰으로 보호하여 CSRF 예외로 한다. GET은 204 no-op이며 미리보기로 정지하지 않는다. 운영 프록시의 URL/access log에서도 토큰 경로를 마스킹해야 한다.

클라이언트의 수신 거부 버튼 제공에는 HTTPS·검증된 발신 도메인·해당 헤더의 DKIM 서명 등 운영 조건이 필요하다. Mailpit의 헤더 표시가 Gmail/Naver의 실제 one-click 표시를 보장하지 않는다. 링크를 전달받은 사람도 pause 권한을 가지므로 외부 공유하지 않는다.

## 설정과 향후 Resend 연결

| 환경변수 | 용도 |
|---|---|
| `LETTER_MAIL_PROVIDER` | local은 강제 mailpit, 그 외 기본 disabled. 향후 명시적으로 resend |
| `RESEND_API_KEY` | 서버 전용 API Key, Git/프런트/로그에 저장하지 않음 |
| `LETTER_FROM` | 인증한 도메인의 발신 주소, 예: `CSLetter <letters@news.example.com>` |
| `AUTH_BASE_URL` | 신뢰할 앱의 절대 주소. Resend는 HTTPS 필수 |
| `RESEND_WEBHOOK_SECRET` | Webhook endpoint의 `whsec_...` 서명 Secret, API Key와 구분 |
| `EMAIL_LINK_SECRET` | 32바이트 이상 난수의 Base64. 변경하면 기존 정지 링크가 무효화되므로 안정적으로 보관 |
| `LETTER_PROVIDER_MIN_INTERVAL_MS` | 기본 600, 발송 호출 간 최소 간격 |

local에서 EMAIL_LINK_SECRET이 없으면 `.local/email-link.key`에 접근권한 600으로 난수를 만들고 재사용한다. 이 폴더는 Git에서 제외하며 지우면 기존 정지 링크가 무효화된다. Resend 설정은 local에서 허용하지 않으며 API Key·유효한 Webhook Secret·HTTPS URL·충분한 link secret 없이는 기동을 거부한다. HTTP 연결 5초·요청 15초 제한이며 Provider 오류 본문을 기록하지 않는다.

사용자가 추후 수행할 순서:

1. Resend 계정을 만들고 발신용 도메인/서브도메인을 등록한다.
2. 대시보드가 제시하는 SPF/DKIM 등 DNS 레코드를 설정하고 검증 완료를 확인한다. 기존 DNS를 임의로 교체하지 않는다. [도메인 가이드](https://resend.com/docs/dashboard/domains/introduction).
3. 발송 및 메시지 조회에 필요한 API Key 권한을 확인하고 서버 Secret으로 주입한다. 발신 주소를 검증한 도메인에 맞춘다.
4. 공개 HTTPS `/api/email/webhooks/resend` endpoint와 위 이벤트를 등록하고 Signing Secret을 주입한다. 프록시가 원문을 바꾸지 않도록 한다.
5. 안정적인 EMAIL_LINK_SECRET·DB 접속값·HTTPS base URL을 준비하고 nonlocal에서 Provider를 활성화한다. M6 자동 실행 전까지 임의의 일반 사용자 발송용 공개 API는 없다.
6. 별도 승인된 테스트 수신자로 접수·Delivered·Bounce·Complaint·DKIM/수신 거부 동작을 검증한다. 인증 메일도 같은 Resend Adapter로 연결했으며 실제 인증·학습 메일 모두 사용자 준비 후 별도 소량 검증한다.

이번 작업은 Resend 계정·DNS·외부 발송·운영 배포를 수행하지 않았다. Gmail/Naver 실제 클라이언트와 DKIM 동작도 아직 검증하지 않았다.

## 개발용 수동 검증

README의 local 실행 후 `csletter-demo@example.com`으로 Magic Link 인증 → `/dev/email` → Fixture 준비 → 다음 Letter 발송 → Mailpit HTML/Text/phone view를 확인한다. Fixture에는 월/수 선택과 빈 커리큘럼에서만 예시 두 글을 넣는다. 기존 구독/Delivery가 있는 일반 계정의 데이터를 변경하지 않는다.

| 개발 API | 조건 |
|---|---|
| `POST /api/dev/email/fixture` | 지정 계정·Mailpit, 기존 사용자 데이터 보호 |
| `POST /api/dev/email/send-next` | Fixture 계정, ACTIVE, 본인 다음 글, 요일 무관 |
| `GET /api/dev/email/deliveries` | 본인의 상태·Message ID·시도 수·전달 결과만 |
| `POST /api/dev/email/deliveries/{id}/retry` | 본인 Delivery, 재시도 기한/대기/상한 유지 |

개발 화면·API는 `(local | test) & !prod`에서만 등록하며 로그인·CSRF를 요구한다. 서비스에서도 Mailpit·Fixture 표시를 다시 확인한다. 일반 사용자 ID 입력칸과 운영 발송 우회 기능은 제공하지 않는다. 자동 실행 연결은 M6이다.

검증에 사용한 로컬 테스트 계정은 두 예시 글을 이미 SENT 처리했다. Fixture는 이를 초기화하지 않는다. 기존 DB를 보존하면서 처음부터 반복하려면 `.env`를 읽은 셸에서 **별도 Compose 프로젝트와 다른 포트**를 사용한다(선택 사항):

```bash
export POSTGRES_PORT=55433 DB_URL=jdbc:postgresql://localhost:55433/csletter
export MAILPIT_SMTP_PORT=11026 MAILPIT_UI_PORT=18026
export SERVER_PORT=8081 AUTH_BASE_URL=http://localhost:8081

docker compose -p csletter-m4-demo up -d --wait postgres mailpit
./gradlew bootRun
# 앱 http://localhost:8081, Mailpit http://localhost:18026 에서 같은 테스트 흐름
# 중지: 앱 Ctrl+C, docker compose -p csletter-m4-demo stop postgres mailpit
```

`-p`가 별도 DB 볼륨을 선택하므로 기존 csletter-local 데이터는 유지한다. 이 선택 환경도 같은 두 예시 글을 한 번씩만 발송한다. 새 글은 정상 CurriculumService 흐름으로 추가해야 하며 SENT를 임의로 초기화하거나 기존 볼륨을 삭제하지 않는다.

## MVP Resend 공유

인증도 기존 Resend Adapter와 공통 Provider 속도 제한을 사용한다. 인증 요청 metadata/서명 Webhook은 별도 관리하고 LetterDelivery를 만들지 않는다. AUTH_FROM 기본 login@csletter.hyungyu.dev, LETTER_FROM 기본 letter@csletter.hyungyu.dev, MAIL_REPLY_TO는 실제 수신 주소다. Hard Bounce/Complaint는 계정 차단 외 90일 수신자 지문도 남겨 재가입 우회를 제한한다. SENT payload는 30일 후 원문만 지우며 재시도 대상은 건드리지 않는다. 탈퇴는 관계·원문을 함께 삭제한다. PRIVACY.md 참고.

## 이메일 디자인

서비스와 같은 강조색 `#5754df`, 강조 배경 `#eeedff`, 페이지 배경 `#f7f8fb`, 제목 `#202332`, 보조 글자 `#707582`, 테두리 `#e9eaf0`를 사용한다. 웹 CSS·외부 폰트·이미지·추적 픽셀에 의존하지 않고 테이블 배치·인라인 CSS·최대 600px 프레임을 기본으로 한다. 작은 화면에는 보조 media query, Outlook에는 조건부 고정 폭 테이블을 제공한다. 모든 클라이언트에서 동일하게 표시된다는 보장은 아니며, 실제 수신 디자인은 사용자가 확인한다.

| 파일 | 책임 |
| --- | --- |
| `EmailLayout`, `email/layout.html` | 공통 브랜드 헤더·카드·미리보기 문구·푸터 |
| `AuthEmailRenderer`, `email/login.html` | 로그인 버튼·10분/1회/같은 브라우저 안내·복사용 주소. URL을 HTML escape |
| `LetterEmailRenderer`, `email/letter.html` | 허용 목록 검증 후 제목·본문·표·코드·인용·출처·구독 관리 스타일 적용 |

`EmailLayout.wrap`에는 내부 렌더러에서 escape/sanitize한 본문만 전달한다. 템플릿의 `%`는 Java 문자열 포맷에 맞춰 `%%`로 쓴다. HTML 외에 텍스트 대체 본문을 제공한다.

### 전체 발송 경로

| 메일·경로 | 렌더러와 적용 범위 |
| --- | --- |
| 가입·로그인 → local Mailpit | `LocalAuthMailSender` → `AuthEmailRenderer`, UTF-8 HTML/텍스트 MIME |
| 가입·로그인 → Resend | `ResendAuthMailSender` → 같은 `AuthEmailRenderer`, 기존 Provider에 html/text 전달 |
| 예약 뉴스레터 | `AutomationService` → `LetterDispatchService.sendDue` → `DispatchStore` → `LetterEmailRenderer` |
| 개발 수동 뉴스레터 | `sendManual` → 같은 뉴스레터 렌더러. 기존 개발 계정·Mailpit 조건 유지 |
| 재시도·복구 | 기존 고정 payload를 Provider에 전달. 재렌더링하지 않음 |

현재 사용자 메일은 인증과 뉴스레터 두 종류이며 미적용 본문 생성 경로는 발견하지 않았다. Provider는 본문을 전송하고 disabled는 발송하지 않는다. 구독·탈퇴 확인용 별도 알림 메일은 구현되어 있지 않다.

디자인 변경은 **새로 생성되는 요청**에 적용한다. 이미 고정된 요청 JSON·Revision·멱등 키·서명 링크와 이전 디자인은 재시도에서 유지하며 DB 원문을 일괄 수정하지 않는다. 인증 POST·토큰 소비·실패 revoke·서명 정지 링크·RFC 8058 헤더·민감 데이터 비노출 정책은 그대로다. 검증 결과와 미검증 항목은 [VERIFICATION.md](VERIFICATION.md)를 따른다.
